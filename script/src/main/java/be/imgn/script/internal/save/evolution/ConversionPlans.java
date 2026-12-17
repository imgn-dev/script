package be.imgn.script.internal.save.evolution;

import be.imgn.script.Mismatch;
import be.imgn.script.internal.layout.ColumnLayout;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.save.BoundedText;
import be.imgn.script.internal.save.SaveFormat;
import be.imgn.script.internal.save.SaveWork;
import be.imgn.script.internal.save.SavedType;
import be.imgn.script.internal.semantics.BuiltinVariants;
import be.imgn.script.internal.semantics.CollectionType;
import be.imgn.script.internal.semantics.FieldSymbol;
import be.imgn.script.internal.semantics.MapType;
import be.imgn.script.internal.semantics.NullableType;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.Type;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// Builds the conversion plans of a save's values (milestone 7 design 9.1, X2 to X5): one per pair of a saved
/// type and a current type, memoised, its contents built from a work list once every holder asked for its plan,
/// so that the fields and variants of named types are asked about after the holders' type changes, once per
/// schema element (X6). The number of plans is bounded by the product of the two schemas' sizes, never by the
/// leaves of a type (FMT5).
final class ConversionPlans {

    /// The plan of values nothing keeps: a dropped variable or field, or one whose mismatch failed.
    static final ConversionPlan DISCARD = new ConversionPlan.Discard();

    /// The plan of values of the unit type `()`, which have no scalars.
    private static final ConversionPlan UNIT = new ConversionPlan.Fill(new Object[0]);

    private static final Set<Answer.Kind> RESET_OR_CONVERT = Set.of(Answer.Kind.RESET, Answer.Kind.CONVERT);
    private static final Set<Answer.Kind> RESET = Set.of(Answer.Kind.RESET);
    private static final Set<Answer.Kind> DROP_OR_RENAME = Set.of(Answer.Kind.DROP, Answer.Kind.RENAME);
    private static final Set<Answer.Kind> RENAME = Set.of(Answer.Kind.RENAME);
    private static final Set<Answer.Kind> REPLACE = Set.of(Answer.Kind.REPLACE);

    private final TypeMatcher types;
    private final Fillers fillers;
    private final Layouts layouts;
    private final MigrationLog log;
    private final SaveSkeleton skeleton;

    /// Each plan of a pair, by the saved type's index and the current type's name. Looked up only.
    private final Map<String, ConversionPlan> plans = new HashMap<>();

    /// The number of struct and sum-type plans built.
    private int built;

    /// The plans whose contents are still to build, each with its saved type's index, in the order they were
    /// made.
    private final ArrayDeque<Pending> pending = new ArrayDeque<>();

    /// The plan of the objects of each saved collection type, by index; `null` for a type no kept holder has.
    private final @Nullable ObjectPlan[] objectPlans;

    ConversionPlans(TypeMatcher types, Fillers fillers, Layouts layouts, MigrationLog log, SaveSkeleton skeleton) {
        this.types = types;
        this.fillers = fillers;
        this.layouts = layouts;
        this.log = log;
        this.skeleton = skeleton;
        this.objectPlans = new ObjectPlan[skeleton.schema().types().size()];
    }

    /// Returns the plan of a holder whose values are of the saved type `saved` and whose current type is
    /// `current`: the values' plan if they fit, or else what the hook answers to `change`.
    ConversionPlan holder(int saved, Type current, Change change) {
        if (types.fit(saved, current) != TypeMatcher.Fit.OTHER) {
            return value(saved, current);
        }
        if (types.mentionsMissing(saved)) {
            return DISCARD;
        }
        var mismatch = change.mismatch();
        // The host answered that a gone type has no current form, so no value of it is kept, converted or not.
        var convertible = change.convertible() && !types.mentionsGone(saved);
        var answer = log.ask(mismatch, convertible ? RESET_OR_CONVERT : RESET);
        return switch (answer.kind()) {
            case RESET -> reset(change, answer);
            case CONVERT -> convert(saved, current, mismatch, answer);
            default -> ConversionPlans.DISCARD;
        };
    }

    private ConversionPlan reset(Change change, Answer answer) {
        if (change.initialises()) {
            return new ConversionPlan.Initialise();
        }
        var scalars = change.reset();
        if (scalars == null) {
            log.refuse(
                    change.mismatch(), answer, "is not possible: the field has no default and its type no zero value");
            return ConversionPlans.DISCARD;
        }
        return new ConversionPlan.Fill(scalars);
    }

    private ConversionPlan convert(int saved, Type current, Mismatch mismatch, Answer answer) {
        var savedType = types.schema().type(saved);
        var savedScalar = savedType instanceof SavedType.JavaClass
                || (savedType instanceof SavedType.Simple(var kind)
                        && kind != SaveFormat.TYPE_SUBSCRIPTION
                        && kind != SaveFormat.TYPE_COROUTINE
                        && kind != SaveFormat.TYPE_UNIT);
        if (!savedScalar || !Fillers.isScalar(current)) {
            log.refuse(mismatch, answer, "is not possible: only values of scalar types convert");
            return ConversionPlans.DISCARD;
        }
        return new ConversionPlan.Converted(Objects.requireNonNull(answer.converter()), current);
    }

    /// Returns the plan of the values of the saved type `saved` as values of `current`, which they fit.
    ConversionPlan value(int saved, Type current) {
        return switch (types.schema().type(saved)) {
            case SavedType.Simple(var kind) when kind == SaveFormat.TYPE_UNIT -> UNIT;
            case SavedType.Simple(var kind) -> new ConversionPlan.Leaf(simpleKind(kind), current, null);
            case SavedType.JavaClass _ ->
                new ConversionPlan.Leaf(
                        ConversionPlan.LeafKind.JAVA,
                        current,
                        TypeMatcher.javaClassOf(NullableType.nonNullBase(current)));
            case SavedType.Struct _ -> memoised(saved, current, false);
            case SavedType.Sum _, SavedType.Option _, SavedType.Result _ -> memoised(saved, current, true);
            case SavedType.Function _ -> new ConversionPlan.Leaf(ConversionPlan.LeafKind.FUNCTION, current, null);
            default -> collection(saved, (CollectionType) current);
        };
    }

    private static ConversionPlan.LeafKind simpleKind(int kind) {
        return switch (kind) {
            case SaveFormat.TYPE_I32 -> ConversionPlan.LeafKind.INT;
            case SaveFormat.TYPE_I64 -> ConversionPlan.LeafKind.LONG;
            case SaveFormat.TYPE_F32 -> ConversionPlan.LeafKind.FLOAT;
            case SaveFormat.TYPE_BOOL -> ConversionPlan.LeafKind.BOOL;
            case SaveFormat.TYPE_SUBSCRIPTION -> ConversionPlan.LeafKind.SUBSCRIPTION;
            case SaveFormat.TYPE_COROUTINE -> ConversionPlan.LeafKind.COROUTINE;
            default -> ConversionPlan.LeafKind.STRING;
        };
    }

    /// Returns the number of struct and sum-type plans built, one per pair of a saved and a current type; for
    /// tests.
    int built() {
        return built;
    }

    private ConversionPlan memoised(int saved, Type current, boolean variants) {
        var key = saved + ":" + TypeMatcher.currentName(current);
        var known = plans.get(key);
        if (known != null) {
            return known;
        }
        ConversionPlan plan = variants
                ? new ConversionPlan.Sum(
                        current, SavedTypes.variantCount(types.schema().type(saved)))
                : new ConversionPlan.Struct(
                        current,
                        ((SavedType.Struct) types.schema().type(saved)).fields().size(),
                        ((StructType) current).symbol().fields().size());
        plans.put(key, plan);
        built++;
        pending.add(new Pending(saved, plan));
        return plan;
    }

    private ConversionPlan collection(int saved, CollectionType current) {
        if (objectPlans[saved] == null) {
            var layout = current instanceof MapType map
                    ? ColumnLayout.ofMap(map, layouts)
                    : ColumnLayout.of(current.elementType(), layouts);
            var plan = new ObjectPlan(current, layout);
            objectPlans[saved] = plan;
            pending.add(new Pending(saved, plan));
        }
        return new ConversionPlan.Leaf(ConversionPlan.LeafKind.COLLECTION, current, null);
    }

    /// Returns the plan of the objects of the saved collection type `type`, or `null` if no kept holder has it.
    @Nullable
    ObjectPlan objectPlan(int type) {
        return objectPlans[type];
    }

    /// Builds the contents of every plan made so far and of those they make, in the order they were made.
    void buildPending() {
        while (!pending.isEmpty()) {
            var next = pending.poll();
            switch (next.plan()) {
                case ConversionPlan.Struct struct -> buildStruct(next.saved(), struct);
                case ConversionPlan.Sum sum -> new VariantPlans(next.saved(), sum).build();
                case ObjectPlan object -> buildObject(next.saved(), object);
                default -> throw new IllegalStateException("no contents to build: " + next.plan());
            }
        }
    }

    private void buildObject(int saved, ObjectPlan plan) {
        switch (types.schema().type(saved)) {
            case SavedType.MapOf(var key, var value) -> {
                var current = (MapType) plan.current();
                plan.setElement(value(key, current.keyType()));
                plan.setValue(value(value, current.valueType()));
            }
            case SavedType.Sequence(var _, var element) ->
                plan.setElement(value(element, ((CollectionType) plan.current()).elementType()));
            default -> throw new IllegalStateException("not a collection type: " + saved);
        }
    }

    private void buildStruct(int saved, ConversionPlan.Struct plan) {
        var savedFields = ((SavedType.Struct) types.schema().type(saved)).fields();
        var currentFields = ((StructType) plan.current()).symbol().fields();
        var offset = 0;
        for (var index = 0; index < currentFields.size(); index++) {
            plan.offsets()[index] = offset;
            plan.counts()[index] =
                    layouts.layoutOf(currentFields.get(index).type()).scalarCount();
            offset += plan.counts()[index];
        }
        var typeName = types.savedName(saved);
        var savedNames = savedFields.stream()
                .map(field -> Objects.requireNonNull(field.name()))
                .toList();
        var fields = new FieldPlans(typeName, TypeMatcher.currentName(plan.current()), savedNames, currentFields);
        for (var index = 0; index < savedFields.size(); index++) {
            fields.match(index, savedFields.get(index).type(), true);
        }
        System.arraycopy(fields.currentField, 0, plan.currentField(), 0, fields.currentField.length);
        System.arraycopy(fields.plans, 0, plan.fieldPlans(), 0, fields.plans.length);
        var filled = fields.fill(true);
        System.arraycopy(filled, 0, plan.fillers(), 0, filled.length);
    }

    /// Matches the fields of one saved struct or variant to the current one's, by name (X2), asking for a
    /// [Mismatch.FieldMissing] per saved field the current one lacks, a [Mismatch.FieldTypeChanged] per field
    /// whose type changed, and a [Mismatch.FieldAdded] per current field nothing fills.
    private final class FieldPlans {

        private final String savedName;
        private final String currentName;
        private final List<String> savedNames;
        private final List<FieldSymbol> currentFields;
        private final int[] currentField;
        private final ConversionPlan[] plans;
        private final boolean[] given;

        /// The saved fields' names, made when a rename is first checked against them. Looked up only.
        private @Nullable Set<String> savedNameSet;

        FieldPlans(String savedName, String currentName, List<String> savedNames, List<FieldSymbol> currentFields) {
            this.savedName = savedName;
            this.currentName = currentName;
            this.savedNames = savedNames;
            this.currentFields = currentFields;
            this.currentField = new int[savedNames.size()];
            this.plans = new ConversionPlan[savedNames.size()];
            this.given = new boolean[currentFields.size()];
            Arrays.fill(plans, ConversionPlans.DISCARD);
            Arrays.fill(currentField, -1);
        }

        /// Matches saved field `index`, of saved type `type`; `withDefaults` whether current fields have
        /// defaults (a struct's) or only zero values (a variant's, language 5.5).
        void match(int index, int type, boolean withDefaults) {
            var name = savedNames.get(index);
            var found = indexOf(name);
            if (found < 0) {
                found = askMissing(name);
            }
            if (found < 0) {
                return;
            }
            given[found] = true;
            currentField[index] = found;
            var field = currentFields.get(found);
            var change = new Change(
                    new Mismatch.FieldTypeChanged(
                            savedName, name, types.savedName(type), TypeMatcher.currentName(field.type())),
                    true,
                    false,
                    withDefaults ? fillers.defaultOrZero(field) : fillers.zero(field.type()));
            plans[index] = holder(type, field.type(), change);
        }

        private int askMissing(String name) {
            var mismatch = new Mismatch.FieldMissing(savedName, name);
            var answer = log.ask(mismatch, DROP_OR_RENAME);
            if (answer.kind() != Answer.Kind.RENAME) {
                return -1;
            }
            var renamed = Objects.requireNonNull(answer.name());
            var found = indexOf(renamed);
            if (found < 0) {
                log.refuse(mismatch, answer, "names no field of the current type");
                return -1;
            }
            if (savedNameSet().contains(renamed) || given[found]) {
                log.refuse(mismatch, answer, "names a field the save also has, or one another field is renamed to");
                return -1;
            }
            return found;
        }

        private Set<String> savedNameSet() {
            var known = savedNameSet;
            if (known == null) {
                known = new HashSet<>(savedNames);
                SaveWork.charge(savedNames.size() + 1L);
                savedNameSet = known;
            }
            return known;
        }

        private int indexOf(String name) {
            for (var index = 0; index < currentFields.size(); index++) {
                if (currentFields.get(index).name().equals(name)) {
                    return index;
                }
            }
            return -1;
        }

        /// Returns what fills each current field no saved field gives: its default or zero value, or a host's
        /// replacement for a [Mismatch.FieldAdded]; `null` for a field a saved one gives, or one left unfilled
        /// because its mismatch failed.
        @Nullable
        Object[] @Nullable [] fill(boolean withDefaults) {
            var filled = new Object[currentFields.size()][];
            for (var index = 0; index < currentFields.size(); index++) {
                if (!given[index]) {
                    var field = currentFields.get(index);
                    var scalars = withDefaults ? fillers.defaultOrZero(field) : fillers.zero(field.type());
                    filled[index] = scalars == null ? askAdded(field) : scalars;
                }
            }
            return filled;
        }

        private @Nullable Object @Nullable [] askAdded(FieldSymbol field) {
            var mismatch = new Mismatch.FieldAdded(currentName, field.name(), TypeMatcher.currentName(field.type()));
            var answer = log.ask(mismatch, REPLACE);
            if (answer.kind() != Answer.Kind.REPLACE) {
                return null;
            }
            var scalars = Fillers.isScalar(field.type()) ? Fillers.hostScalar(answer.value(), field.type()) : null;
            if (scalars == null) {
                log.refuse(mismatch, answer, "is not possible: the field takes a scalar host value of its type");
            }
            return scalars;
        }
    }

    /// Matches the variants of a saved sum type, `Option` or `Result` to the current one's, by name (X2), asking
    /// for a [Mismatch.VariantMissing] per variant saved values select that the current type lacks.
    private final class VariantPlans {

        private final int saved;
        private final ConversionPlan.Sum plan;
        private final SavedType savedType;
        private final int currentCount;

        VariantPlans(int saved, ConversionPlan.Sum plan) {
            this.saved = saved;
            this.plan = plan;
            this.savedType = types.schema().type(saved);
            this.currentCount = BuiltinVariants.variantCount(plan.current());
        }

        void build() {
            var count = SavedTypes.variantCount(savedType);
            var taken = new boolean[currentCount];
            for (var variant = 0; variant < count; variant++) {
                if (skeleton.usesVariant(saved, variant)) {
                    matchVariant(variant, taken);
                }
            }
        }

        private void matchVariant(int variant, boolean[] taken) {
            var name = SavedTypes.variantName(savedType, variant);
            var current = indexOf(name);
            if (current < 0) {
                current = askMissing(name, taken);
            }
            if (current < 0) {
                return;
            }
            taken[current] = true;
            plan.currentVariant()[variant] = current;
            var fieldTypes = SavedTypes.variantFieldTypes(savedType, variant);
            var savedNames = new ArrayList<String>();
            for (var field = 0; field < fieldTypes.size(); field++) {
                savedNames.add(SavedTypes.variantFieldName(savedType, variant, field));
            }
            var currentName =
                    TypeMatcher.currentName(plan.current()) + "." + BuiltinVariants.nameOf(plan.current(), current);
            var fields = new FieldPlans(
                    BoundedText.of(BoundedText.MESSAGE_LENGTH, types.savedName(saved), ".", name),
                    currentName,
                    savedNames,
                    BuiltinVariants.fieldsOf(plan.current(), current));
            for (var field = 0; field < fieldTypes.size(); field++) {
                fields.match(field, fieldTypes.get(field), false);
            }
            plan.currentField()[variant] = fields.currentField;
            plan.fieldPlans()[variant] = fields.plans;
            plan.fillers()[variant] = fields.fill(false);
            plan.fieldSlots()[variant] = slotsOf(current);
        }

        /// Returns, per field of the current variant `tag`, the positions of its scalars in the current type's
        /// layout.
        private int[][] slotsOf(int tag) {
            var fields = BuiltinVariants.fieldsOf(plan.current(), tag);
            var slots = new int[fields.size()][];
            for (var field = 0; field < slots.length; field++) {
                slots[field] = layouts.fieldSlots(plan.current(), tag, field).stream()
                        .mapToInt(Integer::intValue)
                        .toArray();
            }
            return slots;
        }

        private int askMissing(String name, boolean[] taken) {
            var mismatch = new Mismatch.VariantMissing(types.savedName(saved), name);
            var answer = log.ask(mismatch, RENAME);
            if (answer.kind() != Answer.Kind.RENAME) {
                return -1;
            }
            var found = indexOf(Objects.requireNonNull(answer.name()));
            if (found < 0) {
                log.refuse(mismatch, answer, "names no variant of the current type");
                return -1;
            }
            if (taken[found] || savedHasVariant(Objects.requireNonNull(answer.name()))) {
                log.refuse(mismatch, answer, "names a variant the save also has, or one another is renamed to");
                return -1;
            }
            return found;
        }

        private boolean savedHasVariant(String name) {
            for (var variant = 0; variant < SavedTypes.variantCount(savedType); variant++) {
                if (SavedTypes.variantName(savedType, variant).equals(name)) {
                    return true;
                }
            }
            return false;
        }

        private int indexOf(String name) {
            for (var tag = 0; tag < currentCount; tag++) {
                if (BuiltinVariants.nameOf(plan.current(), tag).equals(name)) {
                    return tag;
                }
            }
            return -1;
        }
    }

    /// The plan of the objects of a saved collection type: their current type and columns, and the plans of their
    /// elements, or of a map's keys and values.
    static final class ObjectPlan {

        private final Type current;
        private final ColumnLayout layout;
        private ConversionPlan element = ConversionPlans.DISCARD;
        private ConversionPlan value = ConversionPlans.DISCARD;

        ObjectPlan(Type current, ColumnLayout layout) {
            this.current = current;
            this.layout = layout;
        }

        Type current() {
            return current;
        }

        ColumnLayout layout() {
            return layout;
        }

        /// Returns the plan of the elements, or of a map's keys.
        ConversionPlan element() {
            return element;
        }

        void setElement(ConversionPlan plan) {
            element = plan;
        }

        /// Returns the plan of a map's values.
        ConversionPlan value() {
            return value;
        }

        void setValue(ConversionPlan plan) {
            value = plan;
        }
    }

    /// A plan whose contents are still to build, and the saved type it starts from.
    private record Pending(int saved, Object plan) {}

    /// What a holder whose type changed asks, and how it resets: the mismatch to ask; whether it accepts
    /// `convert`, besides `reset`; whether `reset` runs an initialiser, a module variable's, or keeps a host
    /// variable's value, rather than filling a value; and the scalars of the value `reset` fills, `null` if there
    /// is none.
    static final class Change {

        private final Mismatch mismatch;
        private final boolean convertible;
        private final boolean initialises;
        private final @Nullable Object @Nullable [] reset;

        Change(Mismatch mismatch, boolean convertible, boolean initialises, @Nullable Object @Nullable [] reset) {
            this.mismatch = mismatch;
            this.convertible = convertible;
            this.initialises = initialises;
            this.reset = reset;
        }

        Mismatch mismatch() {
            return mismatch;
        }

        boolean convertible() {
            return convertible;
        }

        boolean initialises() {
            return initialises;
        }

        @Nullable
        Object @Nullable [] reset() {
            return reset;
        }
    }
}
