package be.imgn.script.internal.semantics;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.layout.Limits;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import org.jspecify.annotations.Nullable;

/// Checks what the types of a module contain (milestone 4 design 1.7): no type contains itself (E0257), none nests
/// types more than 32 levels deep (E0259), and none has more than 127 scalars (E0258). These checks come before any
/// layout is computed, since a layout of such a type would recurse forever, or too deep, or grow huge.
///
/// A module may declare a long chain of types, so the walks over types use explicit stacks and work lists, never
/// recursion. Every type it finds at fault, and every type that contains one, joins the erroneous types; a type that
/// contains an erroneous type is not reported itself.
final class TypeContainment {

    /// The separator of the steps of a cycle's path in E0257.
    private static final String PATH_SEPARATOR = ", then ";

    private final BindingContext context;
    private final List<StructSymbol> structs;
    private final Set<StructSymbol> erroneous;

    /// The position of each struct in [#structs], its declaration order. The maps of structs are only looked up,
    /// never iterated, and structs are compared by identity.
    private final Map<StructSymbol, Integer> declarationIndexes = new HashMap<>();

    private final Map<StructSymbol, VisitState> states = new HashMap<>();

    /// The structs in the order the depth-first walk finished them: every struct after those it contains, except
    /// those of a cycle.
    private final List<StructSymbol> finishOrder = new ArrayList<>();

    /// The member sets of the cycles reported, as sorted declaration indexes, so that each cycle is reported once.
    private final Set<List<Integer>> reportedCycles = new HashSet<>();

    /// The nesting depth and scalar count of each struct measured so far.
    private final Map<StructSymbol, Size> sizes = new HashMap<>();

    /// The structs whose size exceeds a limit, with that size, reported in declaration order.
    private final Map<StructSymbol, Size> oversized = new HashMap<>();

    /// Prepares the checks of `structs`, every struct of the module in declaration order, whose fields are defined.
    /// `erroneous` holds the structs already known to be erroneous, and receives those the checks find.
    TypeContainment(BindingContext context, List<StructSymbol> structs, Set<StructSymbol> erroneous) {
        this.context = context;
        this.structs = structs;
        this.erroneous = erroneous;
        for (var index = 0; index < structs.size(); index++) {
            declarationIndexes.put(structs.get(index), index);
        }
    }

    /// Reports the cycles, then the types that exceed a limit.
    void check() {
        for (var struct : structs) {
            if (!states.containsKey(struct)) {
                walkFrom(struct);
            }
        }
        for (var struct : finishOrder) {
            measure(struct);
        }
        for (var struct : structs) {
            var size = oversized.get(struct);
            if (size != null) {
                reportOversized(struct, size);
            }
        }
    }

    /// Walks the structs reachable from `start` depth first, through the fields of struct types, reporting each cycle
    /// met: a field whose struct is on the current path.
    private void walkFrom(StructSymbol start) {
        var path = new ArrayList<PathStep>();
        enter(start, path);
        while (!path.isEmpty()) {
            var step = path.getLast();
            var fields = step.struct().fields();
            if (step.nextField() == fields.size()) {
                states.put(step.struct(), VisitState.FINISHED);
                finishOrder.add(step.struct());
                path.removeLast();
                continue;
            }
            var field = fields.get(step.nextField());
            step.advance();
            var target = containedStruct(field.type());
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

    private void enter(StructSymbol struct, List<PathStep> path) {
        states.put(struct, VisitState.ON_PATH);
        path.add(new PathStep(struct));
    }

    /// Returns the struct a field of type `type` contains directly, or `null` if it contains none.
    private static @Nullable StructSymbol containedStruct(Type type) {
        return type instanceof StructType(var symbol) ? symbol : null;
    }

    /// Reports the cycle that the last field taken on `path` closes by reaching `target`, unless a cycle of the same
    /// structs was reported already, and marks its structs erroneous. It is reported on the struct declared first
    /// among them, with the path from that struct back to itself.
    private void reportCycle(List<PathStep> path, StructSymbol target) {
        var cycleStart = 0;
        while (path.get(cycleStart).struct() != target) {
            cycleStart++;
        }
        var cycle = path.subList(cycleStart, path.size());
        var memberIndexes = new ArrayList<Integer>();
        var first = 0;
        for (var position = 0; position < cycle.size(); position++) {
            var struct = cycle.get(position).struct();
            erroneous.add(struct);
            memberIndexes.add(declarationIndexOf(struct));
            if (declarationIndexOf(struct) < declarationIndexOf(cycle.get(first).struct())) {
                first = position;
            }
        }
        memberIndexes.sort(null);
        if (!reportedCycles.add(memberIndexes)) {
            return;
        }
        var steps = new StringJoiner(PATH_SEPARATOR);
        for (var offset = 0; offset < cycle.size(); offset++) {
            var field = cycle.get((first + offset) % cycle.size()).lastField();
            steps.add("'" + field.name() + "' (" + field.type().displayName() + ")");
        }
        var struct = cycle.get(first).struct();
        context.report(DiagnosticCode.TYPE_CONTAINS_ITSELF, struct.span(), struct.name(), steps.toString());
    }

    private int declarationIndexOf(StructSymbol struct) {
        return requireNonNull(declarationIndexes.get(struct));
    }

    /// Measures `struct`, whose contained structs were measured or found erroneous before: a struct that contains an
    /// erroneous one is erroneous itself, silently; one that exceeds a limit is noted to be reported.
    private void measure(StructSymbol struct) {
        if (erroneous.contains(struct)) {
            return;
        }
        var depth = 1;
        long scalars = 0;
        for (var field : struct.fields()) {
            var contained = containedStruct(field.type());
            if (contained == null) {
                scalars += context.layouts().layoutOf(field.type()).scalarCount();
                continue;
            }
            var containedSize = sizes.get(contained);
            if (containedSize == null) {
                erroneous.add(struct);
                return;
            }
            depth = Math.max(depth, containedSize.depth() + 1);
            scalars += containedSize.scalars();
        }
        var size = new Size(depth, scalars);
        if (depth > Limits.MAX_NESTING || scalars > Limits.MAX_SCALARS) {
            erroneous.add(struct);
            oversized.put(struct, size);
        } else {
            sizes.put(struct, size);
        }
    }

    /// Reports the limit that `struct` exceeds: the nesting depth first, since its scalars are counted only to
    /// that depth.
    private void reportOversized(StructSymbol struct, Size size) {
        if (size.depth() > Limits.MAX_NESTING) {
            context.report(
                    DiagnosticCode.TYPE_NESTED_TOO_DEEPLY,
                    struct.span(),
                    struct.name(),
                    size.depth(),
                    Limits.MAX_NESTING);
        } else {
            context.report(
                    DiagnosticCode.TYPE_TOO_LARGE,
                    struct.span(),
                    struct.name(),
                    "values",
                    size.scalars(),
                    Limits.MAX_SCALARS);
        }
    }

    private enum VisitState {
        ON_PATH,
        FINISHED
    }

    /// A struct on the path of the depth-first walk, with the index of the next of its fields to follow.
    private static final class PathStep {

        private final StructSymbol struct;
        private int nextField;

        PathStep(StructSymbol struct) {
            this.struct = struct;
        }

        StructSymbol struct() {
            return struct;
        }

        int nextField() {
            return nextField;
        }

        void advance() {
            nextField++;
        }

        /// Returns the field followed last, through which the path goes on to the next struct.
        FieldSymbol lastField() {
            return struct.fields().get(nextField - 1);
        }
    }

    /// The nesting depth of a struct (1 for a struct of scalars) and its number of scalars.
    private record Size(int depth, long scalars) {}
}
