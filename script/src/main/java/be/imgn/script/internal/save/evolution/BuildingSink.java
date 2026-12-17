package be.imgn.script.internal.save.evolution;

import be.imgn.script.Mismatch;
import be.imgn.script.internal.layout.ColumnLayout;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.runtime.support.MapStorage;
import be.imgn.script.internal.runtime.support.ProbeBudget;
import be.imgn.script.internal.runtime.support.Storage;
import be.imgn.script.internal.runtime.support.Subscription;
import be.imgn.script.internal.save.CodecTable;
import be.imgn.script.internal.save.SaveFormat;
import be.imgn.script.internal.save.SaveSink;
import be.imgn.script.internal.save.SavedHostVariable;
import be.imgn.script.internal.save.SavedModule;
import be.imgn.script.internal.save.SavedSchema;
import be.imgn.script.internal.semantics.CollectionType;
import be.imgn.script.internal.semantics.NullableType;
import be.imgn.script.internal.semantics.Type;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// The sink of the second decoding of a save being matched (milestone 7 design 9, 10.1 phase 1): builds, detached
/// from any VM, every object and root value the kept state holds, following each value's [ConversionPlan] as the
/// decoder reports its sequences. Objects come before the roots that hold them, and an object's contents after
/// the objects they refer to (post-order), so each reference resolves to an object already built.
///
/// Each sequence writes into a [ScalarTarget]: a storage's columns, or the boxed scalars of one value; the
/// **slots** of a sequence are the positions, in the target's layout, of its values' scalars, composed from the
/// fields and variants above it. Values the plans discard are read and left.
final class BuildingSink extends SequenceFrames<BuildingSink.Build> implements SaveSink {

    private static final Set<Answer.Kind> REPLACE = Set.of(Answer.Kind.REPLACE);
    private static final Set<Answer.Kind> DROP = Set.of(Answer.Kind.DROP);
    private static final ScalarTarget NO_TARGET = new ScalarTarget.Box(new boolean[0], new boolean[0], new Object[0]);
    private static final int TAG_MASK = 0xFF;

    private final Context context;
    private final Layouts layouts;
    private final MigrationLog log;
    private final ValueWalk walk;
    private final JavaValues javaValues;
    private final int objectCount;
    private final ProbeBudget budget;

    /// The objects built, by index; `null` for one the kept state does not hold.
    private final @Nullable Object[] objects;

    /// The builds of the top sequences announced and not begun yet.
    private final ArrayDeque<Build> pendingTops = new ArrayDeque<>();

    /// The object being read and its parts.
    private @Nullable Storage storage;

    private @Nullable ColumnLayout storageLayout;
    private ScalarTarget.@Nullable Box[] captureBoxes = new ScalarTarget.Box[0];
    private ScalarTarget.@Nullable Box handlerBox;

    /// The roots read so far.
    private int roots;

    /// What the building produced.
    private final List<List<DetachedState.VariableValue>> moduleValues = new ArrayList<>();

    private final List<DetachedState.HostValue> hostValues = new ArrayList<>();
    private final List<DetachedState.Registry> registries = new ArrayList<>();
    private final List<DetachedState.KeptSubscription> keptSubscriptions = new ArrayList<>();

    /// The subscription a reload's round trip keeps by identity that the object being read is, if any.
    private @Nullable Subscription keptSubscription;

    BuildingSink(Context context) {
        this.context = context;
        this.layouts = context.layouts();
        this.log = context.log();
        this.walk = context.walk();
        var skeleton = context.skeleton();
        this.objectCount = skeleton.objects().size();
        this.objects = new Object[objectCount];
        this.javaValues = new JavaValues(
                skeleton.schema(),
                context.code(),
                log,
                walk,
                skeleton.javaEntries().size());
        this.budget = ProbeBudget.forInput(context.inputLength());
        for (var module = 0; module < skeleton.modules().size(); module++) {
            moduleValues.add(new ArrayList<>());
        }
    }

    /// Returns the values of the kept modules' variables, per saved module.
    List<List<DetachedState.VariableValue>> moduleValues() {
        return moduleValues;
    }

    List<DetachedState.HostValue> hostValues() {
        return hostValues;
    }

    List<DetachedState.Registry> registries() {
        return registries;
    }

    /// Returns the subscriptions a reload's round trip kept by identity, each with its rebuilt handler.
    List<DetachedState.KeptSubscription> keptSubscriptions() {
        return keptSubscriptions;
    }

    @Override
    public void schema(SavedSchema schema) {
        useSchema(schema);
    }

    @Override
    public void modules(List<SavedModule> modules) {
        // Known from the first decoding.
    }

    @Override
    public void hostVariables(List<SavedHostVariable> hostVariables) {
        // Known from the first decoding.
    }

    @Override
    public void codecValue(int index, int codec, byte[] block) {
        javaValues.codecValue(index, codec, block);
    }

    @Override
    public void enumConstant(int index, int enumClass, String name) {
        javaValues.enumConstant(index, enumClass, name);
    }

    @Override
    public void identityValue(int index, Object object) {
        javaValues.identityValue(index, object);
    }

    @Override
    public void subscriptionIdentity(int index, Subscription subscription) {
        keptSubscription = subscription;
    }

    @Override
    public void beginList(int index, int type, boolean immortal, int length) {
        var plan = walk.reaches(index) ? context.plans().objectPlan(type) : null;
        if (plan == null) {
            pendingTops.add(discard(index));
            return;
        }
        var list = ColumnStorage.create(
                context.code().provider().shape(plan.layout().descriptor()), length);
        beginStorage(index, list, plan.layout(), immortal);
        pendingTops.add(new Build(
                plan.element(), slotsFrom(0, plan.layout().columns().size()), target(), index, Purpose.CONTENTS));
    }

    @Override
    public void beginMap(int index, int type, boolean immortal, int count) {
        var plan = walk.reaches(index) ? context.plans().objectPlan(type) : null;
        if (plan == null) {
            pendingTops.add(discard(index));
            pendingTops.add(discard(index));
            return;
        }
        var map =
                MapStorage.create(context.code().provider().shape(plan.layout().descriptor()), count);
        beginStorage(index, map, plan.layout(), immortal);
        var keys = plan.layout().keyColumns();
        var columns = plan.layout().columns().size();
        pendingTops.add(new Build(plan.element(), slotsFrom(0, keys), target(), index, Purpose.CONTENTS));
        pendingTops.add(new Build(plan.value(), slotsFrom(keys, columns), target(), index, Purpose.CONTENTS));
    }

    private void beginStorage(int index, Storage built, ColumnLayout layout, boolean immortal) {
        if (immortal) {
            built.makeLoadedImmortal();
        }
        storage = built;
        storageLayout = layout;
        objects[index] = built;
    }

    private ScalarTarget target() {
        return ScalarTarget.of(Objects.requireNonNull(storage), Objects.requireNonNull(storageLayout));
    }

    private static int[] slotsFrom(int from, int to) {
        var slots = new int[to - from];
        for (var index = 0; index < slots.length; index++) {
            slots[index] = from + index;
        }
        return slots;
    }

    private Build discard(int holder) {
        return new Build(ConversionPlans.DISCARD, new int[0], NO_TARGET, holder, Purpose.NOTHING);
    }

    @Override
    public void beginFunction(int index, int function) {
        var captures = context.skeleton().schema().functions().get(function).captures();
        var bound = walk.reaches(index) ? context.binding().bound(function) : null;
        var lambda = bound == null ? null : bound.lambda();
        captureBoxes = new ScalarTarget.Box[captures.size()];
        for (var capture = 0; capture < captures.size(); capture++) {
            if (bound == null || lambda == null) {
                pendingTops.add(discard(index));
                continue;
            }
            var current = bound.captureOf()[capture];
            var box = ScalarTarget.box(
                    layouts.layoutOf(lambda.captures().get(current).type()));
            captureBoxes[current] = box;
            var plan = bound.capturePlans()[capture];
            pendingTops.add(new Build(
                    plan,
                    slotsFrom(
                            0,
                            layouts.layoutOf(lambda.captures().get(current).type())
                                    .scalarCount()),
                    box,
                    index,
                    Purpose.CONTENTS));
        }
    }

    @Override
    public void beginSubscription(int index, boolean active, int event, int owner) {
        if (!active) {
            // A cancelled subscription has no event and no handler to read.
            handlerBox = null;
            return;
        }
        var handlerType = context.decisions().handlerTypes()[event];
        if (!walk.reaches(index) || handlerType == null || !context.decisions().keepsModule(owner)) {
            handlerBox = null;
            pendingTops.add(discard(index));
            return;
        }
        var box = ScalarTarget.box(layouts.layoutOf(handlerType));
        handlerBox = box;
        var plan = new ConversionPlan.Leaf(ConversionPlan.LeafKind.FUNCTION, handlerType, null);
        pendingTops.add(new Build(plan, new int[] {0}, box, index, Purpose.CONTENTS));
    }

    @Override
    public void endObject(int index) {
        var object = context.skeleton().objects().get(index);
        if (object.kind() == SaveFormat.OBJECT_MAP && objects[index] instanceof MapStorage map) {
            indexKeys(index, map, object.length());
        } else if (object.kind() == SaveFormat.OBJECT_FUNCTION && walk.reaches(index)) {
            objects[index] = functionValue(object.function());
        } else if (object.kind() == SaveFormat.OBJECT_SUBSCRIPTION) {
            objects[index] = keptOrBuilt(index, object);
        }
        keptSubscription = null;
        storage = null;
        storageLayout = null;
        handlerBox = null;
    }

    /// Indexes the converted keys of `map`, asking a [Mismatch.ValueRejected] (X7) once if two became equal.
    private void indexKeys(int index, MapStorage map, int count) {
        var target = (ScalarTarget.Columns) target();
        var indexer = new MapIndexer(map, target, Objects.requireNonNull(storageLayout), count, budget);
        var answered = false;
        var outcome = indexer.indexNext();
        while (outcome == MapIndexer.Outcome.REPEATED) {
            if (!answered) {
                var mismatch = new Mismatch.ValueRejected(
                        walk.objectPath(index), "two of its keys are equal once converted", null);
                if (log.ask(mismatch, DROP).kind() != Answer.Kind.DROP) {
                    return;
                }
                answered = true;
            }
            indexer.drop();
            outcome = indexer.indexNext();
        }
        if (outcome == MapIndexer.Outcome.EXHAUSTED) {
            log.ask(
                    new Mismatch.ValueRejected(
                            walk.objectPath(index), "its converted keys collide beyond the save's budget", null),
                    Set.of());
            return;
        }
        indexer.publish();
    }

    /// Returns the value of a saved function value object of the function `function`: a value of the lambda it
    /// binds to, with its converted captures, else a value without captures (a rebound, unavailable or cancelled
    /// one, B6); `null` if it has no binding, which leaves a mismatch unresolved.
    private @Nullable FunctionValue functionValue(int function) {
        var bound = context.binding().bound(function);
        if (bound == null) {
            return null;
        }
        var lambda = bound.lambda();
        if (lambda == null) {
            return context.binding().valueWithoutCaptures(function, null);
        }
        var slot = context.code().provider().lambdaSlot(bound.identity(), lambda.captureLayout());
        var value = slot.newValue();
        var ints = 0;
        var floats = 0;
        var longs = 0;
        var references = 0;
        for (var capture = 0; capture < lambda.captures().size(); capture++) {
            var box = captureBoxes[capture];
            var scalars =
                    layouts.layoutOf(lambda.captures().get(capture).type()).scalars();
            var values = box == null ? new Object[scalars.size()] : box.scalars();
            for (var scalar = 0; scalar < scalars.size(); scalar++) {
                switch (scalars.get(scalar).kind()) {
                    case INT -> value.initInt(ints++, intOf(values[scalar]));
                    case FLOAT -> value.initFloat(floats++, values[scalar] instanceof Float real ? real : 0.0f);
                    case LONG -> value.initLong(longs++, values[scalar] instanceof Long integer ? integer : 0L);
                    default -> value.initReference(references++, values[scalar]);
                }
            }
        }
        return value;
    }

    private static int intOf(@Nullable Object scalar) {
        return switch (scalar) {
            case Integer integer -> integer;
            case Boolean bool -> bool ? 1 : 0;
            case null, default -> 0;
        };
    }

    /// Returns whether the handler of the active subscription `subscription` is of a function a `cancel`
    /// answered (B6), so that the subscription loads cancelled. An unavailable handler has no reference.
    private boolean handlerCancelled(SaveSkeleton.SavedObject subscription) {
        var references = subscription.references();
        if (references.size() == 0) {
            return false;
        }
        var target = references.target(0);
        var function = references.kind(0) == References.FUNCTION
                ? target
                : context.skeleton().objects().get(target).function();
        return context.binding().isCancelled(function);
    }

    /// Returns the subscription `index`: the one a reload's round trip keeps by identity, recorded with its
    /// rebuilt handler, or with none if it loads cancelled (R2-S2); else the one built.
    private Subscription keptOrBuilt(int index, SaveSkeleton.SavedObject object) {
        var built = subscription(index, object);
        var kept = keptSubscription;
        if (kept == null) {
            return built;
        }
        if (built.isCancelled()) {
            keptSubscriptions.add(new DetachedState.KeptSubscription(kept, null));
            return built;
        }
        keptSubscriptions.add(new DetachedState.KeptSubscription(kept, built.value()));
        return kept;
    }

    private Subscription subscription(int index, SaveSkeleton.SavedObject object) {
        var decisions = context.decisions();
        var box = handlerBox;
        // A cancelled subscription has no event, and no box.
        var path = box == null ? null : decisions.eventPaths()[object.event()];
        var handler = box == null ? null : box.scalars()[0];
        if (path == null
                || !(handler instanceof FunctionValue value)
                || !decisions.keepsModule(object.owner())
                || handlerCancelled(object)) {
            return Subscription.cancelledMarker();
        }
        return context.code()
                .provider()
                .subscription(
                        path,
                        value,
                        Objects.requireNonNull(decisions.moduleNames()[object.owner()]),
                        decisions.positions()[object.owner()],
                        decisions.sequences()[index]);
    }

    @Override
    public void moduleVariable(int module, int variable) {
        beginRoot(Purpose.MODULE_VARIABLE);
    }

    @Override
    public void hostVariable(int hostVariable) {
        beginRoot(Purpose.HOST_VARIABLE);
    }

    private void beginRoot(Purpose purpose) {
        var root = roots;
        roots++;
        var decisions = context.decisions();
        var plan = decisions.rootPlans()[root];
        var type = decisions.rootTypes()[root];
        if (plan == null || type == null) {
            pendingTops.add(discard(objectCount + root));
            return;
        }
        var layout = layouts.layoutOf(type);
        pendingTops.add(new Build(
                plan, slotsFrom(0, layout.scalarCount()), ScalarTarget.box(layout), objectCount + root, purpose));
    }

    @Override
    public void registryList(int event, int[] subscriptions) {
        // The skeleton has a root per entry of the list, which the coroutines' roots follow.
        roots += subscriptions.length;
        var path = context.decisions().eventPaths()[event];
        if (path == null) {
            return;
        }
        var kept = new ArrayList<Subscription>();
        for (var subscription : subscriptions) {
            if (objects[subscription] instanceof Subscription built && built != null && isActive(built)) {
                kept.add(built);
            }
        }
        registries.add(new DetachedState.Registry(path, kept));
    }

    private static boolean isActive(Subscription subscription) {
        return !subscription.isCancelled();
    }

    @Override
    public void coroutineVariable(int entry, int variable) {
        beginRoot(Purpose.COROUTINE_VARIABLE);
    }

    @Override
    public void coroutineResult(int entry) {
        beginRoot(Purpose.COROUTINE_RESULT);
    }

    @Override
    public void generator(long state) {
        // Known from the first decoding.
    }

    @Override
    public void beginHostArray(String name, int length) {
        // Known from the first decoding.
    }

    @Override
    public void hostColumn(String name, int[] values) {
        // Known from the first decoding.
    }

    @Override
    public void hostColumn(String name, long[] values) {
        // Known from the first decoding.
    }

    @Override
    public void hostColumn(String name, float[] values) {
        // Known from the first decoding.
    }

    @Override
    public void hostColumn(String name, boolean[] values) {
        // Known from the first decoding.
    }

    @Override
    public void end() {
        // Nothing left to build.
    }

    @Override
    Build enterTop(Frame<Build> frame) {
        var build = pendingTops.poll();
        if (build == null) {
            throw new IllegalStateException("a sequence no holder announced");
        }
        start(build, frame.entries());
        return build;
    }

    @Override
    Build enterField(Frame<Build> parent, int field, Frame<Build> frame) {
        var outer = Objects.requireNonNull(parent.state());
        var build = switch (outer.plan()) {
            case ConversionPlan.Struct struct -> structField(outer, struct, field);
            case ConversionPlan.Sum sum -> variantField(outer, sum, parent.variant(), field);
            default -> new Build(ConversionPlans.DISCARD, new int[0], NO_TARGET, outer.holder(), Purpose.NOTHING);
        };
        start(build, frame.entries());
        return build;
    }

    private static Build structField(Build outer, ConversionPlan.Struct struct, int field) {
        var current = struct.currentField()[field];
        if (current < 0) {
            return new Build(ConversionPlans.DISCARD, new int[0], NO_TARGET, outer.holder(), Purpose.NOTHING);
        }
        var slots = new int[struct.counts()[current]];
        System.arraycopy(outer.slots(), struct.offsets()[current], slots, 0, slots.length);
        return new Build(struct.fieldPlans()[field], slots, outer.target(), outer.holder(), Purpose.NOTHING);
    }

    private static Build variantField(Build outer, ConversionPlan.Sum sum, int variant, int field) {
        var current = variant < 0 || sum.currentVariant()[variant] < 0 ? -1 : sum.currentField()[variant][field];
        if (current < 0) {
            return new Build(ConversionPlans.DISCARD, new int[0], NO_TARGET, outer.holder(), Purpose.NOTHING);
        }
        var own = sum.fieldSlots()[variant][current];
        var slots = new int[own.length];
        for (var index = 0; index < own.length; index++) {
            slots[index] = outer.slots()[own[index]];
        }
        return new Build(sum.fieldPlans()[variant][field], slots, outer.target(), outer.holder(), Purpose.NOTHING);
    }

    /// Writes what the plan of `build` fills, for each of `entries`, before the sequence's columns come.
    private static void start(Build build, int[] entries) {
        switch (build.plan()) {
            case ConversionPlan.Fill fill -> {
                for (var entry : entries) {
                    write(build, entry, 0, fill.scalars());
                }
            }
            case ConversionPlan.Struct struct -> {
                for (var field = 0; field < struct.fillers().length; field++) {
                    var filler = struct.fillers()[field];
                    if (filler != null) {
                        for (var entry : entries) {
                            write(build, entry, struct.offsets()[field], filler);
                        }
                    }
                }
            }
            default -> {
                // The columns give everything.
            }
        }
    }

    /// Writes `scalars` at the slots of `build` from `offset`, for entry `entry`.
    private static void write(Build build, int entry, int offset, @Nullable Object[] scalars) {
        for (var index = 0; index < scalars.length; index++) {
            build.target().writeBoxed(entry, build.slots()[offset + index], scalars[index]);
        }
    }

    @Override
    void onTags(Frame<Build> frame, byte[] tags) {
        var build = Objects.requireNonNull(frame.state());
        if (!(build.plan() instanceof ConversionPlan.Sum sum)) {
            return;
        }
        for (var index = 0; index < tags.length; index++) {
            var variant = tags[index] & TAG_MASK;
            var current = sum.currentVariant()[variant];
            if (current < 0) {
                continue;
            }
            var entry = frame.entries()[index];
            build.target().writeInt(entry, build.slots()[0], current);
            var fillers = sum.fillers()[variant];
            for (var field = 0; field < fillers.length; field++) {
                var filler = fillers[field];
                if (filler != null) {
                    var own = sum.fieldSlots()[variant][field];
                    for (var scalar = 0; scalar < own.length; scalar++) {
                        build.target().writeBoxed(entry, build.slots()[own[scalar]], filler[scalar]);
                    }
                }
            }
        }
    }

    @Override
    void onInts(Frame<Build> frame, int[] values) {
        var build = Objects.requireNonNull(frame.state());
        for (var index = 0; index < values.length; index++) {
            switch (build.plan()) {
                case ConversionPlan.Leaf _ ->
                    build.target().writeInt(frame.entries()[index], build.slots()[0], values[index]);
                case ConversionPlan.Converted converted -> convert(frame, index, converted, values[index]);
                default -> {
                    return;
                }
            }
        }
    }

    @Override
    void onLongs(Frame<Build> frame, long[] values) {
        var build = Objects.requireNonNull(frame.state());
        for (var index = 0; index < values.length; index++) {
            switch (build.plan()) {
                case ConversionPlan.Leaf _ ->
                    build.target().writeLong(frame.entries()[index], build.slots()[0], values[index]);
                case ConversionPlan.Converted converted -> convert(frame, index, converted, values[index]);
                default -> {
                    return;
                }
            }
        }
    }

    @Override
    void onFloats(Frame<Build> frame, float[] values) {
        var build = Objects.requireNonNull(frame.state());
        for (var index = 0; index < values.length; index++) {
            switch (build.plan()) {
                case ConversionPlan.Leaf _ ->
                    build.target().writeFloat(frame.entries()[index], build.slots()[0], values[index]);
                case ConversionPlan.Converted converted -> convert(frame, index, converted, values[index]);
                default -> {
                    return;
                }
            }
        }
    }

    @Override
    void onBools(Frame<Build> frame, boolean[] values) {
        var build = Objects.requireNonNull(frame.state());
        for (var index = 0; index < values.length; index++) {
            switch (build.plan()) {
                case ConversionPlan.Leaf _ ->
                    build.target().writeInt(frame.entries()[index], build.slots()[0], values[index] ? 1 : 0);
                case ConversionPlan.Converted converted -> convert(frame, index, converted, values[index]);
                default -> {
                    return;
                }
            }
        }
    }

    @Override
    void onStrings(Frame<Build> frame, @Nullable String[] values) {
        var build = Objects.requireNonNull(frame.state());
        for (var index = 0; index < values.length; index++) {
            switch (build.plan()) {
                case ConversionPlan.Leaf _ ->
                    build.target().writeReference(frame.entries()[index], build.slots()[0], values[index]);
                case ConversionPlan.Converted converted -> convert(frame, index, converted, values[index]);
                default -> {
                    return;
                }
            }
        }
    }

    @Override
    void onReferences(Frame<Build> frame, int[] references) {
        var build = Objects.requireNonNull(frame.state());
        for (var index = 0; index < references.length; index++) {
            switch (build.plan()) {
                case ConversionPlan.Leaf leaf -> {
                    var value = resolve(frame, index, leaf, references[index]);
                    build.target().writeReference(frame.entries()[index], build.slots()[0], value);
                }
                case ConversionPlan.Converted converted ->
                    convert(frame, index, converted, javaValueOf(references[index]));
                default -> {
                    return;
                }
            }
        }
    }

    private @Nullable Object javaValueOf(int reference) {
        return reference == 0 ? null : javaValues.value(reference - 1);
    }

    /// Returns the value a reference of a leaf denotes.
    private @Nullable Object resolve(Frame<Build> frame, int index, ConversionPlan.Leaf leaf, int reference) {
        return switch (leaf.kind()) {
            case JAVA -> checkedJava(frame, index, leaf, reference);
            case COLLECTION ->
                reference == 0
                        ? context.fillers().emptyStorage((CollectionType) leaf.current())
                        : objects[reference - 1];
            case SUBSCRIPTION -> objects[reference];
            case COROUTINE -> context.coroutines().handle(reference);
            default -> functionOf(leaf.current(), reference);
        };
    }

    private @Nullable Object functionOf(Type type, int reference) {
        var function = reference >>> SaveFormat.REFERENCE_FLAG_BITS;
        return switch (reference & ((1 << SaveFormat.REFERENCE_FLAG_BITS) - 1)) {
            case SaveFormat.REFERENCE_OBJECT -> objects[function];
            case SaveFormat.REFERENCE_CONSTANT ->
                context.binding().bound(function) == null
                        ? null
                        : context.binding().valueWithoutCaptures(function, type);
            default -> context.binding().unavailableValue(function, type);
        };
    }

    /// Returns the Java value of `reference`, held where the current type is `leaf`'s, after X3's per-value
    /// check: a value of another class, or a host's `null` replacement where the type is not nullable, is
    /// rejected.
    private @Nullable Object checkedJava(Frame<Build> frame, int index, ConversionPlan.Leaf leaf, int reference) {
        var value = javaValueOf(reference);
        var javaClass = leaf.javaClass();
        if (value == null) {
            var refused =
                    reference != 0 && javaValues.isReplaced(reference - 1) && !(leaf.current() instanceof NullableType);
            if (!refused) {
                return null;
            }
            var expected = javaClass == null ? TypeMatcher.currentName(leaf.current()) : javaClass.getName();
            return replacementOf(
                    rejected(frame, index, leaf.current(), "null is not " + TypeMatcher.withArticle(expected), null));
        }
        if (javaClass == null || javaClass.isInstance(value)) {
            return value;
        }
        var reason = TypeMatcher.withArticle(value.getClass().getName()) + " is not "
                + TypeMatcher.withArticle(javaClass.getName());
        return replacementOf(rejected(frame, index, leaf.current(), reason, value));
    }

    /// Returns the value a replacement from [#rejected] holds, or `null` for none: an unresolved mismatch, which
    /// fails the restore, so that what a reference column holds then is never seen.
    private static @Nullable Object replacementOf(@Nullable Object @Nullable [] replacement) {
        return replacement == null ? null : replacement[0];
    }

    /// Converts `value` with a host's converter (X9, X10) and writes the result. A rejected result that stays
    /// unresolved writes nothing: the restore fails, naming it, and an `i32`, `f32` or `bool` column has no
    /// place for a `null`.
    private void convert(Frame<Build> frame, int index, ConversionPlan.Converted converted, @Nullable Object value) {
        var result = new Object[1];
        var exception = CodecTable.callGuarded(() -> {
            result[0] = converted.converter().apply(value);
            return null;
        });
        @Nullable Object @Nullable [] written;
        if (exception != null) {
            written = rejected(frame, index, converted.current(), "the converter threw " + exception, value);
        } else {
            written = Fillers.hostScalar(result[0], converted.current());
            if (written == null) {
                written = rejected(
                        frame,
                        index,
                        converted.current(),
                        "the converter returned a value that is not "
                                + TypeMatcher.withArticle(TypeMatcher.currentName(converted.current())),
                        result[0]);
            }
        }
        if (written == null) {
            return;
        }
        var build = Objects.requireNonNull(frame.state());
        build.target().writeBoxed(frame.entries()[index], build.slots()[0], written[0]);
    }

    /// Asks a [Mismatch.ValueRejected] for the value `index` of `frame`, and returns its replacement, boxed in an
    /// array of one element (`null` may replace a value of a nullable type), or `null` if the mismatch stays
    /// unresolved.
    private @Nullable Object @Nullable [] rejected(
            Frame<Build> frame, int index, Type current, String reason, @Nullable Object value) {
        var build = Objects.requireNonNull(frame.state());
        var path = walk.path(build.holder(), frame.entries()[index], frame.step());
        var mismatch = new Mismatch.ValueRejected(path, reason, value);
        var answer = log.ask(mismatch, REPLACE);
        if (answer.kind() != Answer.Kind.REPLACE) {
            return null;
        }
        var replacement = Fillers.hostScalar(answer.value(), current);
        if (replacement == null) {
            log.refuse(mismatch, answer, "is not possible: the value is not a scalar host value of its type");
        }
        return replacement;
    }

    @Override
    void onEnd(Frame<Build> frame) {
        var build = Objects.requireNonNull(frame.state());
        var purpose = build.purpose();
        var isRoot = purpose != Purpose.CONTENTS && purpose != Purpose.NOTHING;
        if (frame.field() >= 0 || !isRoot || !(build.target() instanceof ScalarTarget.Box box)) {
            return;
        }
        var root = build.holder() - objectCount;
        var decisions = context.decisions();
        var name = decisions.rootNames()[root];
        switch (purpose) {
            case MODULE_VARIABLE -> {
                var owner = context.skeleton().roots().get(root).owner();
                moduleValues
                        .get(owner)
                        .add(new DetachedState.VariableValue(Objects.requireNonNull(name), box.scalars()));
            }
            case HOST_VARIABLE ->
                hostValues.add(new DetachedState.HostValue(Objects.requireNonNull(name), box.scalars()));
            case COROUTINE_VARIABLE -> {
                var savedRoot = context.skeleton().roots().get(root);
                context.coroutines().storeVariable(savedRoot.owner(), savedRoot.position(), box.scalars());
            }
            case COROUTINE_RESULT ->
                context.coroutines()
                        .storeResult(context.skeleton().roots().get(root).owner(), box.scalars());
            default -> {
                // A capture's or a handler's value, taken when its object ends.
            }
        }
    }

    /// What the building needs of the matching.
    ///
    /// @param skeleton the save's skeleton
    /// @param walk the walk of the kept state
    /// @param plans the conversion plans
    /// @param binding the function binding
    /// @param fillers the zero values and defaults
    /// @param code the current code
    /// @param decisions what matching decided of the holders
    /// @param log the migration log
    /// @param layouts the layouts of the current types
    /// @param inputLength the length of the save, which bounds the work of indexing maps
    /// @param coroutines the coroutines rebuilt
    record Context(
            SaveSkeleton skeleton,
            ValueWalk walk,
            ConversionPlans plans,
            FunctionBinding binding,
            Fillers fillers,
            CurrentCode code,
            Decisions decisions,
            MigrationLog log,
            Layouts layouts,
            int inputLength,
            RestoredCoroutines coroutines) {}

    /// The state of one sequence: its values' plan, the positions of their scalars in the layout of the target
    /// they go to, the holder whose path names them (an object's index, or a root's plus the number of objects),
    /// and what the end of a top sequence completes.
    static final class Build {

        private final ConversionPlan plan;
        private final int[] slots;
        private final ScalarTarget target;
        private final int holder;
        private final Purpose purpose;

        Build(ConversionPlan plan, int[] slots, ScalarTarget target, int holder, Purpose purpose) {
            this.plan = plan;
            this.slots = slots;
            this.target = target;
            this.holder = holder;
            this.purpose = purpose;
        }

        ConversionPlan plan() {
            return plan;
        }

        int[] slots() {
            return slots;
        }

        ScalarTarget target() {
            return target;
        }

        int holder() {
            return holder;
        }

        Purpose purpose() {
            return purpose;
        }
    }

    /// What the end of a top sequence completes.
    enum Purpose {
        CONTENTS,
        MODULE_VARIABLE,
        HOST_VARIABLE,
        COROUTINE_VARIABLE,
        COROUTINE_RESULT,
        NOTHING
    }
}
