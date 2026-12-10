package be.imgn.script.internal.semantics;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.layout.Limits;
import be.imgn.script.internal.layout.ScalarKind;
import java.lang.constant.ClassDesc;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import org.jspecify.annotations.Nullable;

/// Checks what the types of a module contain (milestone 4 design 1.7): no type contains itself (E0257), none nests
/// types more than 32 levels deep (E0259), none has more than 127 scalars and no sum type more than 256 variants
/// (E0258). These checks come before any layout is computed, since a layout of such a type would recurse forever, or
/// too deep, or grow huge.
///
/// A type contains the types of its members: the fields of a struct, the fields of every variant of a sum type. A
/// module may declare a long chain of types, so the walks over types use explicit stacks and work lists, never
/// recursion. Every type it finds at fault, and every type that contains one, joins the erroneous types; a type that
/// contains an erroneous type is not reported itself.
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
        for (var type : finishOrder) {
            measure(type);
        }
        for (var type : types) {
            var size = oversized.get(type);
            if (size != null) {
                reportOversized(type, size);
            }
        }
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
            var target = containedType(step.nextMember().type());
            if (target == null) {
                continue;
            }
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
        path.add(new PathStep(type, membersOf(type)));
    }

    /// Returns the members of `type`, in declaration order: a struct's fields, named as written, or the fields of
    /// a sum type's variants, named after their variant: `Hit.target`, `Heal.0`.
    private static List<Member> membersOf(TypeSymbol type) {
        var members = new ArrayList<Member>();
        switch (type) {
            case StructSymbol struct -> {
                for (var field : struct.fields()) {
                    members.add(new Member(field.name(), field.type()));
                }
            }
            case SumTypeSymbol sum -> {
                for (var variant : sum.variants()) {
                    for (var field : variant.fields()) {
                        members.add(new Member(variant.name() + "." + field.name(), field.type()));
                    }
                }
            }
        }
        return members;
    }

    /// Returns the type a member of type `type` contains directly, or `null` if it contains none.
    private static @Nullable TypeSymbol containedType(Type type) {
        return TypeSymbol.of(type);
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

    /// Measures `type`, whose contained types were measured or found erroneous before: a type that contains an
    /// erroneous one is erroneous itself, silently; one that exceeds a limit is noted to be reported.
    private void measure(TypeSymbol type) {
        if (erroneous.contains(type)) {
            return;
        }
        var size = switch (type) {
            case StructSymbol struct -> measureFields(struct.fields());
            case SumTypeSymbol sum -> measureSumType(sum);
        };
        if (size == null) {
            erroneous.add(type);
        } else if (size.exceedsLimits()) {
            erroneous.add(type);
            oversized.put(type, size);
        } else {
            sizes.put(type, size);
        }
    }

    /// Returns the size of the concatenation of `fields`, as a struct or a variant lays them out, or `null` if one
    /// contains an erroneous type.
    private @Nullable Size measureFields(List<FieldSymbol> fields) {
        var depth = 1;
        var counts = new ScalarCounts();
        for (var field : fields) {
            var contained = containedType(field.type());
            if (contained == null) {
                counts.addScalarsOf(field.type(), context);
                continue;
            }
            var containedSize = sizes.get(contained);
            if (containedSize == null) {
                return null;
            }
            depth = Math.max(depth, containedSize.depth() + 1);
            counts.add(containedSize.counts());
        }
        return new Size(depth, counts, 0);
    }

    /// Returns the size of a sum type, or `null` if a variant contains an erroneous type: a tag, then pools as large
    /// as the variant that needs most of each kind and class (design 7.1).
    private @Nullable Size measureSumType(SumTypeSymbol sum) {
        var depth = 1;
        var counts = new ScalarCounts();
        for (var variant : sum.variants()) {
            var variantSize = measureFields(variant.fields());
            if (variantSize == null) {
                return null;
            }
            depth = Math.max(depth, variantSize.depth());
            counts.widenTo(variantSize.counts());
        }
        counts.addTag();
        return new Size(depth, counts, sum.variants().size());
    }

    /// Reports the limit that `type` exceeds: the nesting depth first, since its scalars are counted only to that
    /// depth, then the variants, then the scalars.
    private void reportOversized(TypeSymbol type, Size size) {
        if (size.depth() > Limits.MAX_NESTING) {
            context.report(
                    DiagnosticCode.TYPE_NESTED_TOO_DEEPLY, type.span(), type.name(), size.depth(), Limits.MAX_NESTING);
        } else if (size.variants() > Limits.MAX_VARIANTS) {
            context.report(
                    DiagnosticCode.TYPE_TOO_LARGE,
                    type.span(),
                    type.name(),
                    "variants",
                    size.variants(),
                    Limits.MAX_VARIANTS);
        } else {
            context.report(
                    DiagnosticCode.TYPE_TOO_LARGE,
                    type.span(),
                    type.name(),
                    "values",
                    size.counts().total(),
                    Limits.MAX_SCALARS);
        }
    }

    private enum VisitState {
        ON_PATH,
        FINISHED
    }

    /// A member of a type: a field of a struct or of a variant.
    ///
    /// @param label how a cycle's path names it: `next`, `Hit.target`, `Heal.0`
    /// @param type its type
    private record Member(String label, Type type) {}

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

    /// The nesting depth of a type (1 for a type of scalars), its scalars by kind, and its number of variants (0 for
    /// a struct).
    private record Size(int depth, ScalarCounts counts, int variants) {

        boolean exceedsLimits() {
            return depth > Limits.MAX_NESTING || variants > Limits.MAX_VARIANTS || counts.total() > Limits.MAX_SCALARS;
        }
    }

    /// The scalars of a layout counted by kind, and the reference scalars by JVM class, as the pools of a sum type
    /// need them (design 7.1).
    private static final class ScalarCounts {

        private long ints;
        private long floats;

        /// The reference scalars of each class, in the order the classes first appear.
        private final Map<ClassDesc, Long> references = new LinkedHashMap<>();

        /// Adds the scalars of a value of `type`, a type that contains no struct or sum type.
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

        long total() {
            var total = ints + floats;
            for (var count : references.values()) {
                total += count;
            }
            return total;
        }
    }
}
