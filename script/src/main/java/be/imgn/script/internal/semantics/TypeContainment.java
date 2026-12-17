package be.imgn.script.internal.semantics;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.layout.Limits;
import be.imgn.script.internal.layout.ScalarKind;
import be.imgn.script.internal.syntax.SourceSpan;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import org.jspecify.annotations.Nullable;

/// Checks what the types of a module contain (milestone 4 design 1.7): no type contains itself (E0257), none
/// nests types more than 32 levels deep (E0259), none has more than 127 scalars and no sum type more than 256
/// variants (E0258). These checks come before any layout is computed, since a layout of such a type would
/// recurse forever, or too deep, or grow huge.
///
/// A type contains the types of its members: the fields of a struct, the fields of every variant of a sum type,
/// and the type arguments of an `Option` or a `Result` among them (`next: Option<Node>` contains a `Node`). A
/// module may declare a long chain of types, so the walks over declared types use explicit stacks and work
/// lists, never recursion; only the type arguments of one member are measured recursively, as deep as the
/// parser lets types nest. Every type it finds at fault, and every type that contains one, joins the erroneous
/// types; a type that contains an erroneous type is not reported itself.
///
/// A collection holds its elements in a storage, not by value (milestone 5 design 1.1): it is one reference
/// scalar whatever its element type, and a cycle through it is recursive data, not an error. It counts one
/// nesting level over its element type, and a function type, which is one reference scalar too (milestone 6
/// design 1.1), one level over the deepest of its parameter and result types, except that a struct or sum type
/// that holds the collection's holder in turn (one of its [TypeComponents]: recursive data, met again through
/// the collection) counts no level there, so every depth is finite. The types are measured one component at a
/// time, each after those its types contain, and within one in the order the walk finished them, each after the
/// types it holds by value. Then the function types that a recursive component holds are measured again for
/// their parameter slots, which count every scalar of the component's types only once those have sizes.
///
/// The types of other modules that the module's types contain are walked and measured with them, also those held
/// only through a collection or a function type (`List<a.P>`, `fn(a.P) -> i32`): their sizes are measured here, not
/// taken from their own modules, and a type of the module that holds one is as large as it is. The types of other
/// modules that only code names (`Option<a.P>` in a function, or any type in a snippet) are measured when first
/// met.
///
/// Once the module's types are checked, it also measures the `Option` and `Result` types that code forms,
/// written or inferred ([#fitsLimits(Type, SourceSpan)]), which may exceed the limits too: `Option<Big>` for a
/// `Big` of 127 scalars.
final class TypeContainment {

    /// The separator of the steps of a cycle's path in E0257.
    private static final String PATH_SEPARATOR = ", then ";

    private final BindingContext context;
    private final List<TypeSymbol> types;
    private final Set<TypeSymbol> erroneous;

    /// The position of each type in [#types], its declaration order. The maps of types are only looked up, never
    /// iterated, and types are compared by identity.
    private final Map<TypeSymbol, Integer> declarationIndexes = new HashMap<>();

    private final Map<TypeSymbol, VisitState> states = new HashMap<>();

    /// The types in the order the depth-first walk finished them: every type after those it contains, except those
    /// of a cycle.
    private final List<TypeSymbol> finishOrder = new ArrayList<>();

    /// The member sets of the cycles reported, as sorted declaration indexes, so that each cycle is reported once.
    private final Set<List<Integer>> reportedCycles = new HashSet<>();

    /// The size of each type measured so far.
    private final Map<TypeSymbol, Size> sizes = new HashMap<>();

    /// The types whose size exceeds a limit, with that size, reported in declaration order.
    private final Map<TypeSymbol, Size> oversized = new HashMap<>();

    /// The component whose types are being measured; empty once they all are.
    private Set<TypeSymbol> currentComponent = Set.of();

    /// How many collections and function types enclose the type being measured, in the type a field or a type
    /// argument wrote.
    private int referenceNesting;

    /// Prepares the checks of `types`, every type of the module in declaration order, whose members are defined.
    /// `erroneous` holds the types already known to be erroneous, and receives those the checks find.
    TypeContainment(BindingContext context, List<TypeSymbol> types, Set<TypeSymbol> erroneous) {
        this.context = context;
        this.types = types;
        this.erroneous = erroneous;
        for (var index = 0; index < types.size(); index++) {
            declarationIndexes.put(types.get(index), index);
        }
    }

    /// Reports the cycles, then the types that exceed a limit.
    void check() {
        for (var type : types) {
            if (!states.containsKey(type)) {
                walkFrom(type);
            }
        }
        walkHeldTypes(0);
        measureByComponents(0);
        for (var type : types) {
            var size = oversized.get(type);
            if (size != null) {
                reportOversized(type.name(), type.span(), size);
            }
        }
    }

    /// Returns whether `type`, a type formed once [#check()] has run, such as an `Option` or a `Result` written or
    /// inferred in code, fits the limits; otherwise reports the limit it exceeds at `span`, naming the type as
    /// displayed (`'Option<Big>' has too many values: 128, the limit is 127`), and returns `false`. A type that
    /// contains an erroneous type fits silently: the error type stands for that one wherever it is written.
    boolean fitsLimits(Type type, SourceSpan span) {
        var size = measureType(type);
        if (size == null || !size.exceedsLimits()) {
            return true;
        }
        reportOversized(type.displayName(), span, size);
        return false;
    }

    /// Walks the types reachable from `start` depth first, through their members of struct or sum types, reporting
    /// each cycle met: a member whose type is on the current path.
    private void walkFrom(TypeSymbol start) {
        var path = new ArrayList<PathStep>();
        enter(start, path);
        while (!path.isEmpty()) {
            var step = path.getLast();
            if (!step.hasNextMember()) {
                states.put(step.type(), VisitState.FINISHED);
                finishOrder.add(step.type());
                path.removeLast();
                continue;
            }
            var target = step.nextMember().target();
            var state = states.get(target);
            if (state == null) {
                enter(target, path);
            } else if (state == VisitState.ON_PATH) {
                reportCycle(path, target);
            }
        }
    }

    private void enter(TypeSymbol type, List<PathStep> path) {
        states.put(type, VisitState.ON_PATH);
        path.add(new PathStep(type, membersOf(type, false)));
    }

    /// Returns the members of `type` that contain a struct or a sum type, in declaration order, once per type they
    /// contain: a struct's fields, named as written, or the fields of a sum type's variants, named after their
    /// variant: `Hit.target`, `Heal.0`. The types a collection holds are among them only if `throughCollections`:
    /// the cycles are those of values held by value.
    private static List<Member> membersOf(TypeSymbol type, boolean throughCollections) {
        var members = new ArrayList<Member>();
        switch (type) {
            case StructSymbol struct -> {
                for (var field : struct.fields()) {
                    addMembers(field.name(), field.type(), members, throughCollections);
                }
            }
            case SumTypeSymbol sum -> {
                for (var variant : sum.variants()) {
                    for (var field : variant.fields()) {
                        addMembers(variant.name() + "." + field.name(), field.type(), members, throughCollections);
                    }
                }
            }
        }
        return members;
    }

    /// Adds to `members` one member labelled `label`, of type `type`, for each struct or sum type `type`
    /// contains: itself, or the type arguments of an `Option` or a `Result`, left to right, at any depth, and
    /// the element types of collections and the parameter and result types of function types if
    /// `throughCollections`.
    private static void addMembers(String label, Type type, List<Member> members, boolean throughCollections) {
        var pending = new ArrayDeque<Type>();
        pending.push(type);
        while (!pending.isEmpty()) {
            switch (pending.pop()) {
                case OptionType(var valueType) -> pending.push(valueType);
                case ResultType(var valueType, var errorType) -> {
                    pending.push(errorType);
                    pending.push(valueType);
                }
                case CollectionType collection -> {
                    if (throughCollections) {
                        pending.push(collection.elementType());
                    }
                }
                case FunctionType function -> {
                    if (throughCollections) {
                        pending.push(function.resultType());
                        for (var parameterType : function.parameterTypes().reversed()) {
                            pending.push(parameterType);
                        }
                    }
                }
                case Type other -> {
                    var contained = TypeSymbol.of(other);
                    if (contained != null) {
                        members.add(new Member(label, type, contained));
                    }
                }
            }
        }
    }

    /// Reports the cycle that the last member taken on `path` closes by reaching `target`, unless a cycle of the
    /// same types was reported already, and marks its types erroneous. It is reported on the type declared first
    /// among them, with the path from that type back to itself.
    private void reportCycle(List<PathStep> path, TypeSymbol target) {
        var cycleStart = 0;
        while (path.get(cycleStart).type() != target) {
            cycleStart++;
        }
        var cycle = path.subList(cycleStart, path.size());
        var memberIndexes = new ArrayList<Integer>();
        var first = 0;
        for (var position = 0; position < cycle.size(); position++) {
            var type = cycle.get(position).type();
            erroneous.add(type);
            memberIndexes.add(declarationIndexOf(type));
            if (declarationIndexOf(type) < declarationIndexOf(cycle.get(first).type())) {
                first = position;
            }
        }
        memberIndexes.sort(null);
        if (!reportedCycles.add(memberIndexes)) {
            return;
        }
        var steps = new StringJoiner(PATH_SEPARATOR);
        for (var offset = 0; offset < cycle.size(); offset++) {
            var member = cycle.get((first + offset) % cycle.size()).lastMember();
            steps.add("'" + member.label() + "' (" + member.type().displayName() + ")");
        }
        var type = cycle.get(first).type();
        context.report(DiagnosticCode.TYPE_CONTAINS_ITSELF, type.span(), type.name(), steps.toString());
    }

    private int declarationIndexOf(TypeSymbol type) {
        return requireNonNull(declarationIndexes.get(type));
    }

    /// Walks, as [#walkFrom(TypeSymbol)] does, every type that no walk reached and that a type the walks finished
    /// from the position `from` of [#finishOrder] on holds through a collection or a function type, and so on for
    /// the types those walks finish: the types of other modules that this module's types hold only there
    /// (`List<a.P>`, `fn(a.P) -> i32`), which are measured with them. Every type of the module is walked already,
    /// and those of other modules were checked when their modules were compiled, so these walks meet no cycle.
    private void walkHeldTypes(int from) {
        for (var index = from; index < finishOrder.size(); index++) {
            for (var member : membersOf(finishOrder.get(index), true)) {
                if (!states.containsKey(member.target())) {
                    walkFrom(member.target());
                }
            }
        }
    }

    /// Measures `type`, a type of another module that no walk reached, and the types it contains that none reached
    /// either: a type met in a type that code forms once [#check()] has run (`Option<a.P>` in a function of the
    /// module, or any type in a snippet), which no type of the module contains. It is measured as the module's
    /// types are, outside any collection or function type; then the measure of the type being formed goes on.
    private void measureUnreached(TypeSymbol type) {
        var from = finishOrder.size();
        walkFrom(type);
        walkHeldTypes(from);
        var enclosingNesting = referenceNesting;
        var enclosingComponent = currentComponent;
        referenceNesting = 0;
        measureByComponents(from);
        referenceNesting = enclosingNesting;
        currentComponent = enclosingComponent;
    }

    /// Measures every type the walk finished from the position `from` of [#finishOrder] on, one component at a
    /// time, each after the components its types contain; within a component, in the order the walk finished them,
    /// so each after the types it holds by value. The types finished before `from` were measured before, and
    /// contain none of these.
    private void measureByComponents(int from) {
        var finished = List.copyOf(finishOrder.subList(from, finishOrder.size()));
        var finishIndexes = new HashMap<TypeSymbol, Integer>();
        for (var index = 0; index < finished.size(); index++) {
            finishIndexes.put(finished.get(index), index);
        }
        var contained = new HashMap<TypeSymbol, List<TypeSymbol>>();
        for (var type : finished) {
            var targets = new ArrayList<TypeSymbol>();
            for (var member : membersOf(type, true)) {
                if (finishIndexes.containsKey(member.target())) {
                    targets.add(member.target());
                }
            }
            contained.put(type, targets);
        }
        for (var component : TypeComponents.of(finished, contained)) {
            var ordered = new ArrayList<>(component);
            ordered.sort(Comparator.comparing(type -> requireNonNull(finishIndexes.get(type))));
            currentComponent = new HashSet<>(component);
            for (var type : ordered) {
                measure(type);
            }
            currentComponent = Set.of();
            if (isRecursive(component, contained)) {
                measureFunctionSlotsAgain(ordered);
            }
        }
    }

    /// Returns whether a type of `component` contains a type of it, `contained` listing what each type
    /// contains: a component of one type that does not contain itself meets no type again.
    private static boolean isRecursive(List<TypeSymbol> component, Map<TypeSymbol, List<TypeSymbol>> contained) {
        var first = component.getFirst();
        return component.size() > 1 || requireNonNull(contained.get(first)).contains(first);
    }

    /// Measures again the parameter slots of the function types that the types of a recursive component hold,
    /// in the order `ordered` gives, now that each of its types has a size. While the component was measured, a
    /// type of it met again through a function type counted no slots, since its size was not known yet:
    /// `Option<fn(Node, Node)>` in a field of `Node` seemed to take none. Now no component is being measured,
    /// so every type is taken from [#sizes] and a parameter of a type of the component counts all its scalars.
    /// Only the slots are taken from this measure: a type met again deepens it. A type whose function types
    /// exceed the limit is noted to be reported; one that contains such a type is erroneous, silently, as
    /// [#measure(TypeSymbol)] makes it.
    private void measureFunctionSlotsAgain(List<TypeSymbol> ordered) {
        for (var type : ordered) {
            var size = sizes.get(type);
            if (size == null) {
                continue;
            }
            var measured = measureMembers(type);
            if (measured == null) {
                sizes.remove(type);
                erroneous.add(type);
            } else if (measured.functionSlots() > Limits.MAX_FUNCTION_VALUE_PARAMETER_SLOTS) {
                sizes.remove(type);
                erroneous.add(type);
                oversized.put(type, size.withFunctionSlots(measured.functionSlots()));
            }
        }
    }

    /// Measures `type`, whose contained types were measured or found erroneous before: a type that contains an
    /// erroneous one is erroneous itself, silently; one that exceeds a limit is noted to be reported.
    private void measure(TypeSymbol type) {
        if (erroneous.contains(type)) {
            return;
        }
        var size = measureMembers(type);
        if (size == null) {
            erroneous.add(type);
        } else if (size.exceedsLimits()) {
            erroneous.add(type);
            oversized.put(type, size);
        } else {
            sizes.put(type, size);
        }
    }

    /// Returns the size of a value of `type`, made of its members, or `null` if one contains an erroneous type.
    private @Nullable Size measureMembers(TypeSymbol type) {
        return switch (type) {
            case StructSymbol struct -> measureTypes(fieldTypesOf(struct.fields()));
            case SumTypeSymbol sum -> measureSumType(sum);
        };
    }

    /// Returns the size of the concatenation of values of `types`, as a struct or a variant lays them out, or `null`
    /// if one contains an erroneous type.
    private @Nullable Size measureTypes(List<Type> types) {
        var depth = 1;
        var counts = new ScalarCounts();
        var functionSlots = 0;
        for (var type : types) {
            var size = measureType(type);
            if (size == null) {
                return null;
            }
            depth = Math.max(depth, size.depth() + 1);
            counts.add(size.counts());
            functionSlots = Math.max(functionSlots, size.functionSlots());
        }
        return new Size(depth, counts, 0, functionSlots);
    }

    /// Returns the size of a value of `type`, or `null` if it contains an erroneous type: a built-in or engine
    /// struct's size, of its fields, which the engine checked (milestone 4 design 8.1); a module's struct's or sum
    /// type's size, measured before (first, for a type of another module that no walk reached), or no size at all
    /// inside a collection if it is of the component being measured; an `Option` or a `Result` measured as a sum
    /// type of its variants, `Some(T) | None` or `Ok(T) | Err(E)`; a collection's; or the scalars of any other
    /// type, at depth 0, since it contains no type.
    private @Nullable Size measureType(Type type) {
        if (type instanceof StructType(var struct) && !(struct.origin() instanceof TypeOrigin.ModuleOrigin)) {
            return measureTypes(fieldTypesOf(struct.fields()));
        }
        var declared = TypeSymbol.of(type);
        if (declared != null) {
            if (!states.containsKey(declared)) {
                measureUnreached(declared);
            }
            return referenceNesting > 0 && currentComponent.contains(declared) ? Size.metAgain() : sizes.get(declared);
        }
        return switch (type) {
            case OptionType(var valueType) -> measureVariants(List.of(List.of(valueType), List.of()));
            case ResultType(var valueType, var errorType) ->
                measureVariants(List.of(List.of(valueType), List.of(errorType)));
            case CollectionType collection -> measureCollection(collection);
            case FunctionType function -> measureFunction(function);
            default -> {
                var counts = new ScalarCounts();
                counts.addScalarsOf(type, context);
                yield new Size(0, counts, 0, 0);
            }
        };
    }

    /// Returns the size of a collection, or `null` if its element type contains an erroneous type: one reference
    /// scalar, one level deeper than its element type, where a type of the component being measured counts
    /// no level.
    private @Nullable Size measureCollection(CollectionType collection) {
        referenceNesting++;
        var element = measureType(collection.elementType());
        referenceNesting--;
        if (element == null) {
            return null;
        }
        var counts = new ScalarCounts();
        counts.addScalarsOf(collection, context);
        return new Size(element.depth() + 1, counts, 0, element.functionSlots());
    }

    /// Returns the size of a function type, or `null` if one of its parameter or result types contains an
    /// erroneous type: one reference scalar, a function value, one level deeper than the deepest of those
    /// types, where a type of the component being measured counts no level (milestone 6 design 1.1). A function
    /// value refers to its types' values as a collection refers to its elements, never by value. Its parameters
    /// take one slot per scalar of their types, as the parameters of a call through a value of the type
    /// ([Limits#MAX_FUNCTION_VALUE_PARAMETER_SLOTS]), counted from their measured sizes, so that no layout is
    /// computed here: a type of the component being measured, met again through the function, counts none until
    /// [#measureFunctionSlotsAgain(List)] measures the component's function types again.
    private @Nullable Size measureFunction(FunctionType function) {
        var types = new ArrayList<Type>(function.parameterTypes());
        types.add(function.resultType());
        var depth = 0;
        var functionSlots = 0;
        var parameterSlots = 0L;
        referenceNesting++;
        try {
            for (var index = 0; index < types.size(); index++) {
                var size = measureType(types.get(index));
                if (size == null) {
                    return null;
                }
                depth = Math.max(depth, size.depth());
                functionSlots = Math.max(functionSlots, size.functionSlots());
                if (index < function.parameterTypes().size()) {
                    parameterSlots += size.counts().slots();
                }
            }
        } finally {
            referenceNesting--;
        }
        var counts = new ScalarCounts();
        counts.addScalarsOf(function, context);
        return new Size(depth + 1, counts, 0, (int) Math.max(functionSlots, parameterSlots));
    }

    /// Returns the size of a sum type, or `null` if a variant contains an erroneous type.
    private @Nullable Size measureSumType(SumTypeSymbol sum) {
        var variants = new ArrayList<List<Type>>();
        for (var variant : sum.variants()) {
            variants.add(fieldTypesOf(variant.fields()));
        }
        return measureVariants(variants);
    }

    /// Returns the size of a sum type whose variants hold values of the types `variants` lists, or `null` if one
    /// contains an erroneous type: a tag, then pools as large as the variant that needs most of each kind and class
    /// (design 7.1).
    private @Nullable Size measureVariants(List<List<Type>> variants) {
        var depth = 1;
        var counts = new ScalarCounts();
        var functionSlots = 0;
        for (var variant : variants) {
            var variantSize = measureTypes(variant);
            if (variantSize == null) {
                return null;
            }
            depth = Math.max(depth, variantSize.depth());
            counts.widenTo(variantSize.counts());
            functionSlots = Math.max(functionSlots, variantSize.functionSlots());
        }
        counts.addTag();
        return new Size(depth, counts, variants.size(), functionSlots);
    }

    private static List<Type> fieldTypesOf(List<FieldSymbol> fields) {
        var types = new ArrayList<Type>();
        for (var field : fields) {
            types.add(field.type());
        }
        return types;
    }

    /// Reports at `span` the limit that the type named `name`, of size `size`, exceeds: the nesting depth first, since
    /// its scalars are counted only to that depth, then the variants, then the scalars.
    private void reportOversized(String name, SourceSpan span, Size size) {
        if (size.depth() > Limits.MAX_NESTING) {
            context.report(DiagnosticCode.TYPE_NESTED_TOO_DEEPLY, span, name, size.depth(), Limits.MAX_NESTING);
        } else if (size.variants() > Limits.MAX_VARIANTS) {
            context.report(DiagnosticCode.TYPE_TOO_LARGE, span, name, "variants", size.variants(), Limits.MAX_VARIANTS);
        } else if (size.functionSlots() > Limits.MAX_FUNCTION_VALUE_PARAMETER_SLOTS) {
            context.report(
                    DiagnosticCode.TYPE_TOO_LARGE,
                    span,
                    name,
                    "parameter slots",
                    size.functionSlots(),
                    Limits.MAX_FUNCTION_VALUE_PARAMETER_SLOTS);
        } else {
            context.report(
                    DiagnosticCode.TYPE_TOO_LARGE,
                    span,
                    name,
                    "values",
                    size.counts().total(),
                    Limits.MAX_SCALARS);
        }
    }

    private enum VisitState {
        ON_PATH,
        FINISHED
    }

    /// A member of a type: a field of a struct or of a variant, as it leads to one struct or sum type it contains.
    ///
    /// @param label how a cycle's path names it: `next`, `Hit.target`, `Heal.0`
    /// @param type its type: `Node`, `Option<Node>`
    /// @param target the struct or sum type it contains
    private record Member(String label, Type type, TypeSymbol target) {}

    /// A type on the path of the depth-first walk, with the index of the next of its members to follow.
    private static final class PathStep {

        private final TypeSymbol type;
        private final List<Member> members;
        private int nextMember;

        PathStep(TypeSymbol type, List<Member> members) {
            this.type = type;
            this.members = members;
        }

        TypeSymbol type() {
            return type;
        }

        boolean hasNextMember() {
            return nextMember < members.size();
        }

        /// Returns the next member to follow, and moves past it.
        Member nextMember() {
            var member = members.get(nextMember);
            nextMember++;
            return member;
        }

        /// Returns the member followed last, through which the path goes on to the next type.
        Member lastMember() {
            return members.get(nextMember - 1);
        }
    }

    /// The size of a type: how deep it nests types, its scalars, its variants if it is a sum type, and the most
    /// parameter slots of a function type it is or holds.
    private record Size(int depth, ScalarCounts counts, int variants, int functionSlots) {

        /// Returns the size a type met again through a collection counts for: no level, no scalar.
        static Size metAgain() {
            return new Size(0, new ScalarCounts(), 0, 0);
        }

        /// Returns this size with `slots` as the most parameter slots of a function type it is or holds.
        Size withFunctionSlots(int slots) {
            return new Size(depth, counts, variants, slots);
        }

        boolean exceedsLimits() {
            return depth > Limits.MAX_NESTING
                    || variants > Limits.MAX_VARIANTS
                    || counts.total() > Limits.MAX_SCALARS
                    || functionSlots > Limits.MAX_FUNCTION_VALUE_PARAMETER_SLOTS;
        }
    }

    /// The scalars of a layout counted by kind, and the reference scalars by JVM class, as the pools of a sum type
    /// need them (design 7.1).
    private static final class ScalarCounts {

        private long ints;
        private long floats;

        /// The reference scalars of each class, in the order the classes first appear.
        private final Map<ClassDesc, Long> references = new LinkedHashMap<>();

        /// Adds the scalars of a value of `type`, a type that contains no struct, sum type, `Option` or `Result`.
        void addScalarsOf(Type type, BindingContext context) {
            for (var scalar : context.layouts().layoutOf(type).scalars()) {
                if (scalar.kind() == ScalarKind.INT) {
                    ints++;
                } else if (scalar.kind() == ScalarKind.FLOAT) {
                    floats++;
                } else {
                    references.merge(scalar.jvmClass(), 1L, Long::sum);
                }
            }
        }

        /// Adds `other`'s scalars after these, as a struct or a variant concatenates its fields.
        void add(ScalarCounts other) {
            ints += other.ints;
            floats += other.floats;
            for (var entry : other.references.entrySet()) {
                references.merge(entry.getKey(), entry.getValue(), Long::sum);
            }
        }

        /// Makes room for `other`'s scalars in pools shared with these: each kind and class as many as the larger.
        void widenTo(ScalarCounts other) {
            ints = Math.max(ints, other.ints);
            floats = Math.max(floats, other.floats);
            for (var entry : other.references.entrySet()) {
                references.merge(entry.getKey(), entry.getValue(), Math::max);
            }
        }

        /// Adds the `int` tag of a sum type.
        void addTag() {
            ints++;
        }

        /// Returns the JVM slots the scalars take as parameters: two for a `long`, one for any other.
        long slots() {
            return total() + references.getOrDefault(ConstantDescs.CD_long, 0L);
        }

        long total() {
            var total = ints + floats;
            for (var count : references.values()) {
                total += count;
            }
            return total;
        }
    }
}
