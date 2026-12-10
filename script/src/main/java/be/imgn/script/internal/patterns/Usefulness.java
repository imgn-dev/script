package be.imgn.script.internal.patterns;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.patterns.Constructor.Interval;
import be.imgn.script.internal.semantics.BoundPattern;
import be.imgn.script.internal.semantics.Type;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// The usefulness algorithm of Maranget ("Warnings for pattern matching", 2007, section 3), with its witnesses
/// (section 5): a row is useful against a matrix if some value matches the row and no row of the matrix
/// (milestone 4 design 4.6).
///
/// The recursion of the paper goes one level deeper per column consumed, and a struct may have thousands of fields,
/// so the search keeps its own stack of [Frame]s instead of the thread's: each frame tries the sub-problems of one
/// step in turn, and turns the witness of the first useful one into a witness of its own problem.
final class Usefulness {

    private static final Outcome NOT_USEFUL = new Outcome(false, null);

    private final PatternHeads heads;
    private final Columns columns;
    private final PatternBudget budget;

    Usefulness(PatternHeads heads, Columns columns, PatternBudget budget) {
        this.heads = heads;
        this.columns = columns;
        this.budget = budget;
    }

    /// Returns whether `row` is useful against `matrix`, whose columns it has.
    boolean isUseful(PatternMatrix matrix, List<BoundPattern> row) {
        return search(matrix, row).useful();
    }

    /// Returns a value of `matrix`'s one column that no row matches, or `null` if the rows match every value: the
    /// usefulness of the true wildcard.
    @Nullable
    Witness missingValue(PatternMatrix matrix) {
        var outcome = search(matrix, List.of(PatternHeads.ANY));
        return outcome.useful() ? requireNonNull(outcome.witnesses()).head() : null;
    }

    private Outcome search(PatternMatrix matrix, List<BoundPattern> row) {
        Deque<Frame> frames = new ArrayDeque<>();
        var outcome = start(new Problem(matrix, row), frames);
        while (outcome == null || !frames.isEmpty()) {
            outcome = outcome == null ? tryNextChild(frames) : propagate(outcome, frames);
        }
        return requireNonNull(outcome);
    }

    /// Answers `problem` at once, or pushes the frame that will answer it and returns `null`.
    private @Nullable Outcome start(Problem problem, Deque<Frame> frames) {
        var matrix = problem.matrix();
        var row = problem.row();
        if (row.isEmpty()) {
            return matrix.hasNoRows() ? new Outcome(true, null) : NOT_USEFUL;
        }
        if (matrix.hasNoRows()) {
            return new Outcome(true, anyValues(matrix.columns()));
        }
        frames.push(frameFor(matrix, row));
        return null;
    }

    /// Starts the next sub-problem of the top frame, or pops the frame, not useful, when none is left.
    private @Nullable Outcome tryNextChild(Deque<Frame> frames) {
        var child = requireNonNull(frames.peek()).nextChild();
        if (child == null) {
            frames.pop();
            return NOT_USEFUL;
        }
        return start(child, frames);
    }

    /// Hands `outcome`, the answer to the top frame's current sub-problem, to that frame: a useful one answers the
    /// frame's own problem; otherwise the frame goes on with its next sub-problem.
    private static @Nullable Outcome propagate(Outcome outcome, Deque<Frame> frames) {
        if (!outcome.useful()) {
            return null;
        }
        var frame = frames.pop();
        return new Outcome(true, frame.witnessesFrom(outcome.witnesses()));
    }

    private static Witnesses anyValues(List<Type> types) {
        Witnesses witnesses = null;
        for (var index = types.size() - 1; index >= 0; index--) {
            witnesses = new Witnesses(Witness.any(types.get(index)), witnesses);
        }
        return requireNonNull(witnesses);
    }

    /// Returns the frame of the problem of `row`, which has a column, against `matrix`, which has a row: by the
    /// head of the row, alternatives are tried in turn, a constructor specialises both, a type pattern specialises
    /// by the cells it may match, and a wildcard specialises by every constructor of the column when the matrix's
    /// head constructors form a complete set (the cells of a class column always do), or else goes on with the
    /// default matrix.
    private Frame frameFor(PatternMatrix matrix, List<BoundPattern> row) {
        var type = matrix.headType();
        var head = heads.head(row.getFirst(), type);
        if (head instanceof Head.Alternatives(var alternatives)) {
            return new AlternativesFrame(matrix, row, alternatives);
        }
        var expanded = matrix.withHeadAlternativesExpanded(heads, budget);
        var present = expanded.headConstructors(heads);
        if (head instanceof Head.Constructed(var constructor, var _)) {
            return constructor instanceof Constructor.Cell typeTest
                    ? typeTestFrame(expanded, row, typeTest, present)
                    : new SpecialisingFrame(expanded, row, specialisationsOf(constructor, present));
        }
        var complete = columns.completeSet(present, type);
        return complete != null
                ? new SpecialisingFrame(expanded, row, complete)
                : new DefaultFrame(expanded, row, columns.missing(present, type));
    }

    /// Returns the frame of `row`, whose head is a type pattern, against `matrix`: on a column of a Java class, the
    /// cells the pattern covers or may match, the row being kept in each, so that it is found unreachable only when
    /// every cell it may match is covered (design 4.6); on a column of an opaque type, whose one cell only a
    /// wildcard covers, the default matrix.
    private Frame typeTestFrame(
            PatternMatrix matrix, List<BoundPattern> row, Constructor.Cell typeTest, Collection<Constructor> present) {
        var type = matrix.headType();
        var cells = columns.cellsMatchedBy(typeTest, present, type);
        return cells == null
                ? new DefaultFrame(matrix, row, Witness.any(type))
                : new SpecialisingFrame(matrix, row, cells);
    }

    /// Returns the constructors to specialise by for a row whose head is `constructor`: the disjoint intervals of
    /// an interval, split at the bounds of the column's intervals, or the constructor itself.
    private static List<Constructor> specialisationsOf(Constructor constructor, Collection<Constructor> present) {
        if (!(constructor instanceof Interval interval)) {
            return List.of(constructor);
        }
        var bounds = new ArrayList<Interval>();
        bounds.add(interval);
        for (var other : present) {
            if (other instanceof Interval otherInterval) {
                bounds.add(otherInterval);
            }
        }
        return List.copyOf(IntervalSplit.of(bounds).within(interval));
    }

    /// A witness for each column of a problem, the first column's first; `null` for no column.
    private record Witnesses(Witness head, @Nullable Witnesses tail) {}

    /// The answer to a problem: whether its row is useful, and then witnesses of a value that matches the row and
    /// no row of the matrix, meaningful when the row is made of wildcards.
    private record Outcome(boolean useful, @Nullable Witnesses witnesses) {}

    /// A problem: is `row` useful against `matrix`?
    private record Problem(PatternMatrix matrix, List<BoundPattern> row) {}

    /// One step of the search: the sub-problems of a problem, tried in turn until one is useful.
    private interface Frame {

        /// Returns the next sub-problem, or `null` when every one was tried.
        @Nullable
        Problem nextChild();

        /// Returns the witnesses of the problem, given those of the useful sub-problem last returned.
        @Nullable
        Witnesses witnessesFrom(@Nullable Witnesses childWitnesses);
    }

    /// Tries each alternative at the head of the row in place of the alternatives.
    private final class AlternativesFrame implements Frame {

        private final PatternMatrix matrix;
        private final List<BoundPattern> row;
        private final List<BoundPattern> alternatives;
        private int next;

        AlternativesFrame(PatternMatrix matrix, List<BoundPattern> row, List<BoundPattern> alternatives) {
            this.matrix = matrix;
            this.row = row;
            this.alternatives = alternatives;
        }

        @Override
        public @Nullable Problem nextChild() {
            if (next == alternatives.size()) {
                return null;
            }
            var alternativeRow = PatternMatrix.replacingHead(row, List.of(alternatives.get(next++)));
            budget.charge(alternativeRow.size());
            return new Problem(matrix, alternativeRow);
        }

        @Override
        public @Nullable Witnesses witnessesFrom(@Nullable Witnesses childWitnesses) {
            return childWitnesses;
        }
    }

    /// Specialises the matrix and the row by each constructor in turn; a witness of a specialised problem is
    /// rebuilt with the constructor around the witnesses of its arguments.
    private final class SpecialisingFrame implements Frame {

        private final PatternMatrix matrix;
        private final List<BoundPattern> row;
        private final List<Constructor> constructors;
        private int next;

        SpecialisingFrame(PatternMatrix matrix, List<BoundPattern> row, List<Constructor> constructors) {
            this.matrix = matrix;
            this.row = row;
            this.constructors = constructors;
        }

        @Override
        public @Nullable Problem nextChild() {
            while (next < constructors.size()) {
                var constructor = constructors.get(next++);
                var type = matrix.headType();
                var arity = columns.argumentTypes(constructor, type).size();
                var specialisedRow = specialiseRow(constructor, arity, type);
                if (specialisedRow != null) {
                    budget.charge(specialisedRow.size());
                    return new Problem(matrix.specialise(constructor, heads, columns, budget), specialisedRow);
                }
            }
            return null;
        }

        /// Returns the row specialised by `constructor`. The row's head covers or may match every cell of the frame
        /// (a wildcard, or a type pattern and the cells [Columns#cellsMatchedBy] gives), so it is kept in each.
        private @Nullable List<BoundPattern> specialiseRow(Constructor constructor, int arity, Type type) {
            if (constructor instanceof Constructor.Cell) {
                return PatternMatrix.replacingHead(row, List.of());
            }
            return PatternMatrix.specialiseRow(row, constructor, arity, heads.head(row.getFirst(), type));
        }

        @Override
        public @Nullable Witnesses witnessesFrom(@Nullable Witnesses childWitnesses) {
            var constructor = constructors.get(next - 1);
            var type = matrix.headType();
            var arity = columns.argumentTypes(constructor, type).size();
            var arguments = new ArrayList<Witness>(arity);
            var rest = childWitnesses;
            for (var index = 0; index < arity; index++) {
                var current = requireNonNull(rest);
                arguments.add(current.head());
                rest = current.tail();
            }
            return new Witnesses(new Witness(constructor, type, arguments), rest);
        }
    }

    /// Goes on with the default matrix and the rest of the row, whose head is a wildcard; a witness of that problem
    /// is completed with a value of the head column that no constructor of the matrix builds.
    private final class DefaultFrame implements Frame {

        private final PatternMatrix matrix;
        private final List<BoundPattern> row;
        private final Witness missing;
        private boolean tried;

        DefaultFrame(PatternMatrix matrix, List<BoundPattern> row, Witness missing) {
            this.matrix = matrix;
            this.row = row;
            this.missing = missing;
        }

        @Override
        public @Nullable Problem nextChild() {
            if (tried) {
                return null;
            }
            tried = true;
            return new Problem(matrix.defaultMatrix(heads, budget), row.subList(1, row.size()));
        }

        @Override
        public @Nullable Witnesses witnessesFrom(@Nullable Witnesses childWitnesses) {
            return new Witnesses(missing, childWitnesses);
        }
    }
}
