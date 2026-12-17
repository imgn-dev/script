package be.imgn.script.internal.patterns;

import be.imgn.script.internal.java.DeclaredClass;
import be.imgn.script.internal.patterns.ClauseMatrix.CellState;
import be.imgn.script.internal.patterns.ClauseMatrix.Clause;
import be.imgn.script.internal.patterns.ClauseMatrix.Column;
import be.imgn.script.internal.patterns.ClauseMatrix.Fate;
import be.imgn.script.internal.patterns.Constructor.Interval;
import be.imgn.script.internal.semantics.BoundPattern;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.BuiltinVariants;
import be.imgn.script.internal.semantics.JavaClassType;
import be.imgn.script.internal.semantics.NullType;
import be.imgn.script.internal.semantics.NullableType;
import be.imgn.script.internal.semantics.OpaqueType;
import be.imgn.script.internal.semantics.OptionType;
import be.imgn.script.internal.semantics.ResultType;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.SumType;
import be.imgn.script.internal.semantics.Type;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.SequencedCollection;
import java.util.TreeMap;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/// Builds the decision tree of a `match` or an `if let` (milestone 4 design 7.7) by Maranget's algorithm
/// ("Compiling pattern matching to good decision trees", 2008), over the patterns as [PatternHeads] reads them for
/// the usefulness check.
///
/// At each step, the first row whose patterns are all wildcards is a leaf (a guard leaf going on with the rows after
/// its arm's, if the arm has a guard); otherwise the leftmost column whose first row has a constructor is tested:
///
/// - a struct, `()` or the type of `null` needs no test: its one constructor is taken apart;
/// - a sum type, an `Option` or a `Result` is a [DecisionTree.TagSwitch] over the tags present, without default when
///   they are every tag; a `bool` a [DecisionTree.BoolTest]; a nullable value a [DecisionTree.NullTest];
/// - an `i32` column of literals only is an [DecisionTree.IntSwitch], one with a range a binary search of
///   [DecisionTree.IntRangeTest]s over its disjoint intervals;
/// - an `i64` column is a binary [DecisionTree.LongRangeTest] of the first row's literal or range;
/// - a Java enum is a chain of [DecisionTree.EnumTest]s in row order, its last constant untested when every one is
///   listed;
/// - a string column with literals is a [DecisionTree.StringSwitch], whose default tests the ranges; `f32` patterns,
///   string ranges and type patterns, which overlap, are binary tests of the first row's pattern ([ValueSets]);
/// - on a column of a Java class, the cells of design 4.6 that the tests on the path leave possible settle a type
///   pattern without a test when it covers all of them (so the last cell is taken untested), and drop it when it is
///   disjoint from all of them.
///
/// Every matrix built charges the budget, which ends the build with [PatternBudget.Exhausted]. The tree may be as
/// deep as the scrutinee has positions, so the builder keeps its own stack of pending nodes rather than recursing.
final class DecisionTreeBuilder {

    private static final DecisionTree FAIL = new DecisionTree.Fail();

    private final PatternHeads heads;
    private final Columns columns;
    private final ClassCells classCells;
    private final PatternBudget budget;

    DecisionTreeBuilder(PatternHeads heads, Columns columns, ClassCells classCells, PatternBudget budget) {
        this.heads = heads;
        this.columns = columns;
        this.classCells = classCells;
        this.budget = budget;
    }

    /// Returns the decision tree of `rows`, the rows of a `match` or `if let` on a scrutinee of type `scrutinee`:
    /// each pattern with its arm's index and whether the arm has a guard. A value no row matches leads to
    /// [DecisionTree.Fail].
    DecisionTree build(Type scrutinee, List<Row> rows) {
        var clauses = new ArrayList<Clause>(rows.size());
        for (var row : rows) {
            clauses.add(new Clause(List.of(row.pattern()), row.arm(), row.guarded(), List.of()));
        }
        budget.charge(clauses.size());
        return build(new ClauseMatrix(List.of(new Column(scrutinee, Occurrence.SCRUTINEE, null)), clauses));
    }

    /// Returns the decision tree of the rows of `start`.
    DecisionTree build(ClauseMatrix start) {
        Deque<Task> tasks = new ArrayDeque<>();
        Deque<DecisionTree> built = new ArrayDeque<>();
        tasks.push(new Expand(start));
        while (!tasks.isEmpty()) {
            switch (tasks.pop()) {
                case Expand(var matrix) -> schedule(nodeOf(matrix), tasks, built);
                case Assemble(var node) -> built.push(node.assembler().assemble(popChildren(built, node)));
            }
        }
        return built.pop();
    }

    /// Schedules the children of `node` to be built, first child first, then `node` itself.
    private static void schedule(Node node, Deque<Task> tasks, Deque<DecisionTree> built) {
        if (node.children().isEmpty()) {
            built.push(node.assembler().assemble(List.of()));
            return;
        }
        tasks.push(new Assemble(node));
        for (var child : node.children().reversed()) {
            tasks.push(new Expand(child));
        }
    }

    private static List<DecisionTree> popChildren(Deque<DecisionTree> built, Node node) {
        var children = new ArrayList<DecisionTree>(node.children().size());
        for (var index = 0; index < node.children().size(); index++) {
            children.add(built.pop());
        }
        Collections.reverse(children);
        return children;
    }

    /// Returns the node `matrix` begins with, rewriting the matrix as long as a step needs no node of its own.
    private Node nodeOf(ClauseMatrix matrix) {
        var current = matrix;
        while (true) {
            if (current.clauses().isEmpty()) {
                return Node.leaf(FAIL);
            }
            var column = firstTestedColumn(current);
            if (column < 0) {
                return leafOf(current);
            }
            var step = stepOn(current, column);
            if (step instanceof Node node) {
                return node;
            }
            current = ((Rewritten) step).matrix();
        }
    }

    /// Returns the leftmost column where the first row's pattern is not a wildcard, or -1 if there is none.
    private int firstTestedColumn(ClauseMatrix matrix) {
        var first = matrix.clauses().getFirst();
        for (var column = 0; column < matrix.columns().size(); column++) {
            if (!(matrix.head(first, column, heads) instanceof Head.Wildcard)) {
                return column;
            }
        }
        return -1;
    }

    /// Returns the leaf of the first row, whose patterns are all wildcards.
    private Node leafOf(ClauseMatrix matrix) {
        var first = matrix.clauses().getFirst();
        var bindings = matrix.firstRowBindings();
        if (!first.guarded()) {
            return Node.leaf(new DecisionTree.Leaf(first.arm(), bindings));
        }
        return new Node(
                children -> new DecisionTree.GuardLeaf(first.arm(), bindings, children.getFirst()),
                List.of(matrix.afterGuard(budget)));
    }

    /// Returns the step that tests column `column`, whose first row has a constructor.
    private Step stepOn(ClauseMatrix matrix, int column) {
        if (matrix.hasAlternatives(column, heads)) {
            return new Rewritten(matrix.expandAlternatives(column, heads, budget));
        }
        var type = matrix.columns().get(column).type();
        return switch (type) {
            case BuiltinType builtin -> builtinStep(matrix, column, builtin);
            case StructType _ -> new Rewritten(takenApart(matrix, column, Columns.SINGLE));
            case NullType _ -> new Rewritten(takenApart(matrix, column, Columns.NULL));
            case SumType _, OptionType _, ResultType _ -> tagSwitch(matrix, column);
            case NullableType _ -> nullTest(matrix, column);
            case JavaClassType(var declaredClass) ->
                declaredClass.javaClass().isEnum()
                        ? enumTests(matrix, column, declaredClass)
                        : classStep(matrix, column, declaredClass);
            case OpaqueType _ -> typeTest(matrix, column, null);
            default -> throw new IllegalStateException("no pattern tests a value of type " + type.displayName());
        };
    }

    private Step builtinStep(ClauseMatrix matrix, int column, BuiltinType type) {
        return switch (type) {
            case BOOL -> boolTest(matrix, column);
            case I32 -> intTests(matrix, column);
            case I64 -> longTest(matrix, column);
            case F32 -> floatTest(matrix, column);
            case STRING -> stringTests(matrix, column);
            case UNIT -> new Rewritten(takenApart(matrix, column, Columns.SINGLE));
            default -> throw new IllegalStateException("no pattern tests a value of type " + type.displayName());
        };
    }

    /// Returns the rows of column `column` taken apart by `constructor`: specialised by it, the column replaced by
    /// the constructor's argument columns.
    private ClauseMatrix takenApart(ClauseMatrix matrix, int column, Constructor constructor) {
        return matrix.specialise(
                column,
                argumentColumns(matrix.columns().get(column), constructor),
                rowConstructor -> rowConstructor.covers(constructor),
                heads,
                budget);
    }

    /// Returns the columns of the arguments of `constructor` on `column`: the fields of a struct or of a variant,
    /// and the non-null value of a nullable value, at the same occurrence.
    private List<Column> argumentColumns(Column column, Constructor constructor) {
        var types = columns.argumentTypes(constructor, column.type());
        var occurrence = column.occurrence();
        var arguments = new ArrayList<Column>(types.size());
        for (var index = 0; index < types.size(); index++) {
            var argumentOccurrence = switch (constructor) {
                case Constructor.Single _ -> occurrence.field(index);
                case Constructor.Tag(var tag) -> occurrence.variantField(tag, index);
                default -> occurrence;
            };
            arguments.add(new Column(types.get(index), argumentOccurrence, null));
        }
        return arguments;
    }

    private Node tagSwitch(ClauseMatrix matrix, int column) {
        var type = matrix.columns().get(column).type();
        var tags = new ArrayList<Integer>();
        for (var constructor : matrix.constructors(column, heads)) {
            tags.add(((Constructor.Tag) constructor).tag());
        }
        Collections.sort(tags);
        var children = new ArrayList<ClauseMatrix>();
        for (var tag : tags) {
            children.add(takenApart(matrix, column, new Constructor.Tag(tag)));
        }
        var complete = tags.size() == BuiltinVariants.variantCount(type);
        if (!complete) {
            children.add(matrix.defaultMatrix(column, heads, budget));
        }
        var occurrence = matrix.columns().get(column).occurrence();
        return new Node(
                trees -> {
                    var cases = new ArrayList<DecisionTree.Case>(tags.size());
                    for (var index = 0; index < tags.size(); index++) {
                        cases.add(new DecisionTree.Case(tags.get(index), trees.get(index)));
                    }
                    return new DecisionTree.TagSwitch(occurrence, cases, complete ? null : trees.getLast());
                },
                children);
    }

    private Node boolTest(ClauseMatrix matrix, int column) {
        var occurrence = matrix.columns().get(column).occurrence();
        return new Node(
                trees -> new DecisionTree.BoolTest(occurrence, trees.get(0), trees.get(1)),
                List.of(
                        takenApart(matrix, column, new Constructor.BoolValue(true)),
                        takenApart(matrix, column, new Constructor.BoolValue(false))));
    }

    private Node nullTest(ClauseMatrix matrix, int column) {
        var occurrence = matrix.columns().get(column).occurrence();
        return new Node(
                trees -> new DecisionTree.NullTest(occurrence, trees.get(0), trees.get(1)),
                List.of(takenApart(matrix, column, Columns.NULL), takenApart(matrix, column, Columns.NON_NULL)));
    }

    /// Returns the tests of an `i32` column: a switch when its patterns are literals, else a binary search over its
    /// disjoint intervals.
    private Node intTests(ClauseMatrix matrix, int column) {
        var intervals = new ArrayList<Interval>();
        var literalsOnly = true;
        for (var constructor : matrix.constructors(column, heads)) {
            var interval = (Interval) constructor;
            intervals.add(interval);
            literalsOnly &= interval.low() == interval.high();
        }
        var occurrence = matrix.columns().get(column).occurrence();
        if (literalsOnly) {
            return intSwitch(matrix, column, intervals, occurrence);
        }
        var split = IntervalSplit.of(intervals).intervals();
        var children = new ArrayList<ClauseMatrix>(split.size());
        for (var interval : split) {
            children.add(takenApart(matrix, column, interval));
        }
        return new Node(trees -> rangeSearch(occurrence, split, trees, 0, split.size()), children);
    }

    /// Returns a binary search for the `i32` at `occurrence` over `intervals`, from `from` included to `to`
    /// excluded, `trees` holding the tree of each interval: each test splits the intervals into two halves and
    /// compares with the upper bound of the lower half only, the tests above it having ruled out the values below.
    /// It recurses once per halving, so at most 33 levels deep.
    private static DecisionTree rangeSearch(
            Occurrence occurrence, List<Interval> intervals, List<DecisionTree> trees, int from, int to) {
        if (to - from == 1) {
            return trees.get(from);
        }
        var middle = (from + to) >>> 1;
        var lowerHalf = rangeSearch(occurrence, intervals, trees, from, middle);
        var upperHalf = rangeSearch(occurrence, intervals, trees, middle, to);
        var highOfLowerHalf = intervals.get(middle - 1).high();
        return new DecisionTree.IntRangeTest(occurrence, Integer.MIN_VALUE, highOfLowerHalf, lowerHalf, upperHalf);
    }

    private Node intSwitch(ClauseMatrix matrix, int column, List<Interval> literals, Occurrence occurrence) {
        var sorted = new ArrayList<>(literals);
        sorted.sort((first, second) -> Integer.compare(first.low(), second.low()));
        var children = new ArrayList<ClauseMatrix>(sorted.size() + 1);
        for (var literal : sorted) {
            children.add(takenApart(matrix, column, literal));
        }
        children.add(matrix.defaultMatrix(column, heads, budget));
        return new Node(
                trees -> {
                    var cases = new TreeMap<Integer, DecisionTree>();
                    for (var index = 0; index < sorted.size(); index++) {
                        cases.put(sorted.get(index).low(), trees.get(index));
                    }
                    return new DecisionTree.IntSwitch(occurrence, cases, trees.getLast());
                },
                children);
    }

    /// Returns a chain of tests of the constants of an enum column, in the order of the rows; when they are every
    /// constant, the last is taken without a test.
    private Node enumTests(ClauseMatrix matrix, int column, DeclaredClass enumClass) {
        var present = matrix.constructors(column, heads);
        var complete = columns.completeSet(present, matrix.columns().get(column).type()) != null;
        var constants = new ArrayList<String>(present.size());
        var children = new ArrayList<ClauseMatrix>(present.size() + 1);
        for (var constructor : present) {
            constants.add(((Constructor.EnumConstant) constructor).name());
            children.add(takenApart(matrix, column, constructor));
        }
        if (!complete) {
            children.add(matrix.defaultMatrix(column, heads, budget));
        }
        var occurrence = matrix.columns().get(column).occurrence();
        return new Node(trees -> enumChain(occurrence, enumClass, constants, trees, complete), children);
    }

    private static DecisionTree enumChain(
            Occurrence occurrence,
            DeclaredClass enumClass,
            List<String> constants,
            List<DecisionTree> trees,
            boolean complete) {
        var untested = complete ? constants.size() - 1 : constants.size();
        var chain = trees.get(untested);
        for (var index = untested - 1; index >= 0; index--) {
            chain = new DecisionTree.EnumTest(occurrence, enumClass, constants.get(index), trees.get(index), chain);
        }
        return chain;
    }

    /// Returns a binary test of the first row's `i64` literal or range.
    private Node longTest(ClauseMatrix matrix, int column) {
        var tested = (Constructor.LongInterval) firstConstructor(matrix, column);
        var occurrence = matrix.columns().get(column).occurrence();
        return binaryTest(
                matrix,
                column,
                tested,
                null,
                null,
                trees -> new DecisionTree.LongRangeTest(
                        occurrence, tested.low(), tested.high(), trees.get(0), trees.get(1)));
    }

    /// Returns a binary test of the first row's `f32` pattern.
    private Node floatTest(ClauseMatrix matrix, int column) {
        var tested = firstConstructor(matrix, column);
        var check = switch (tested) {
            case Constructor.FloatValue(var value) when Float.isNaN(value) -> new DecisionTree.FloatCheck.IsNaN();
            case Constructor.FloatValue(var value) when value == 0.0f -> new DecisionTree.FloatCheck.Identical(value);
            case Constructor.FloatValue(var value) -> new DecisionTree.FloatCheck.Equals(value);
            case Constructor.FloatInterval(var low, var high, var inclusive) ->
                new DecisionTree.FloatCheck.InRange(low, high, inclusive);
            default -> throw new IllegalStateException("not an f32 pattern: " + tested);
        };
        var occurrence = matrix.columns().get(column).occurrence();
        return binaryTest(
                matrix,
                column,
                tested,
                null,
                null,
                trees -> new DecisionTree.FloatTest(occurrence, check, trees.get(0), trees.get(1)));
    }

    /// Returns the tests of a string column: a switch over its literals while it has some, whose default keeps the
    /// rows of ranges, else a binary test of the first row's range.
    private Node stringTests(ClauseMatrix matrix, int column) {
        var literals = new ArrayList<Constructor.StringValue>();
        for (var constructor : matrix.constructors(column, heads)) {
            if (constructor instanceof Constructor.StringValue literal) {
                literals.add(literal);
            }
        }
        var occurrence = matrix.columns().get(column).occurrence();
        if (literals.isEmpty()) {
            var tested = (Constructor.StringInterval) firstConstructor(matrix, column);
            return binaryTest(
                    matrix,
                    column,
                    tested,
                    null,
                    null,
                    trees -> new DecisionTree.StringRangeTest(
                            occurrence, tested.low(), tested.high(), tested.inclusive(), trees.get(0), trees.get(1)));
        }
        var children = new ArrayList<ClauseMatrix>(literals.size() + 1);
        for (var literal : literals) {
            children.add(matrix.specialise(
                    column, List.of(), rowConstructor -> ValueSets.contains(rowConstructor, literal), heads, budget));
        }
        children.add(matrix.tested(
                column,
                rowConstructor -> rowConstructor instanceof Constructor.StringValue ? Fate.RULED_OUT : Fate.KEEP,
                null,
                heads,
                budget));
        return new Node(
                trees -> {
                    var cases = new LinkedHashMap<String, DecisionTree>();
                    for (var index = 0; index < literals.size(); index++) {
                        cases.put(literals.get(index).value(), trees.get(index));
                    }
                    return new DecisionTree.StringSwitch(occurrence, cases, trees.getLast());
                },
                children);
    }

    /// Returns the step on a column of a Java class: its cells computed when it is first tested, then the type
    /// patterns that the cells still possible settle or rule out taken without a test, else a type test.
    private Step classStep(ClauseMatrix matrix, int column, DeclaredClass declaredClass) {
        var known = matrix.columns().get(column).cells();
        if (known == null) {
            var cells = classCells.of(declaredClass, namedClasses(matrix.constructors(column, heads)));
            known = new CellState(cells, cells.cellClasses());
        }
        var state = known;
        Function<Constructor, Fate> byCells = constructor -> fateByCells(constructor, state);
        if (decidesSomeRow(matrix, column, byCells)) {
            return new Rewritten(matrix.tested(column, byCells, state, heads, budget));
        }
        return typeTest(matrix, column, state);
    }

    /// Returns whether `fate` settles or rules out the pattern of some row in column `column`.
    private boolean decidesSomeRow(ClauseMatrix matrix, int column, Function<Constructor, Fate> fate) {
        for (var clause : matrix.clauses()) {
            if (matrix.head(clause, column, heads) instanceof Head.Constructed(var constructor, var _)
                    && fate.apply(constructor) != Fate.KEEP) {
                return true;
            }
        }
        return false;
    }

    /// Returns what the cells still possible decide about a type pattern: settled when it covers every one, ruled
    /// out when it is disjoint from every one.
    private static Fate fateByCells(Constructor constructor, CellState state) {
        var cls = ((Constructor.Cell) constructor).cls();
        var coversAll = true;
        var disjointFromAll = true;
        for (var cellClass : state.remaining()) {
            var relation = state.cells().relation(cls, cellClass);
            coversAll &= relation == ClassCells.Relation.COVERS;
            disjointFromAll &= relation == ClassCells.Relation.DISJOINT;
        }
        if (coversAll) {
            return Fate.SETTLED;
        }
        return disjointFromAll ? Fate.RULED_OUT : Fate.KEEP;
    }

    /// Returns a binary type test of the first row's type pattern (design 7.7): on the *yes* path, the rows of a
    /// supertype lose their test and those of a provably disjoint type are dropped; on the *no* path, the rows of a
    /// subtype are dropped. The cells still possible, if the column has them, follow each path.
    private Node typeTest(ClauseMatrix matrix, int column, @Nullable CellState state) {
        var tested = (Constructor.Cell) firstConstructor(matrix, column);
        CellState yesCells = null;
        CellState noCells = null;
        if (state != null) {
            yesCells = remainingCells(state, tested.cls(), ClassCells.Relation.DISJOINT);
            noCells = remainingCells(state, tested.cls(), ClassCells.Relation.COVERS);
        }
        var occurrence = matrix.columns().get(column).occurrence();
        return binaryTest(
                matrix,
                column,
                tested,
                yesCells,
                noCells,
                trees -> new DecisionTree.TypeTest(occurrence, tested.cls(), trees.get(0), trees.get(1)));
    }

    /// Returns `state` without the cells to which a type pattern of `tested` relates as `excluded`.
    private static CellState remainingCells(CellState state, DeclaredClass tested, ClassCells.Relation excluded) {
        var remaining = new ArrayList<DeclaredClass>();
        for (var cellClass : state.remaining()) {
            if (state.cells().relation(tested, cellClass) != excluded) {
                remaining.add(cellClass);
            }
        }
        return new CellState(state.cells(), remaining);
    }

    /// Returns a binary test of `tested`, the first row's pattern in column `column`: the *yes* path keeps the
    /// rows whose pattern contains it, without their test, and drops those disjoint from it; the *no* path drops
    /// the rows whose pattern it contains ([ValueSets]).
    private Node binaryTest(
            ClauseMatrix matrix,
            int column,
            Constructor tested,
            @Nullable CellState yesCells,
            @Nullable CellState noCells,
            Assembler assembler) {
        var yes = matrix.tested(
                column, rowConstructor -> fateWhenMatched(rowConstructor, tested), yesCells, heads, budget);
        var no = matrix.tested(
                column,
                rowConstructor -> ValueSets.contains(tested, rowConstructor) ? Fate.RULED_OUT : Fate.KEEP,
                noCells,
                heads,
                budget);
        return new Node(assembler, List.of(yes, no));
    }

    private static Fate fateWhenMatched(Constructor rowConstructor, Constructor tested) {
        if (ValueSets.contains(rowConstructor, tested)) {
            return Fate.SETTLED;
        }
        return ValueSets.disjoint(rowConstructor, tested) ? Fate.RULED_OUT : Fate.KEEP;
    }

    private Constructor firstConstructor(ClauseMatrix matrix, int column) {
        var head = matrix.head(matrix.clauses().getFirst(), column, heads);
        if (!(head instanceof Head.Constructed(var constructor, var _))) {
            throw new IllegalStateException("the first row does not test the column");
        }
        return constructor;
    }

    private static List<DeclaredClass> namedClasses(SequencedCollection<Constructor> constructors) {
        var classes = new ArrayList<DeclaredClass>();
        for (var constructor : constructors) {
            if (constructor instanceof Constructor.Cell(var cls)) {
                classes.add(cls);
            }
        }
        return classes;
    }

    /// A row of the patterns to build a tree for: a whole pattern of an arm.
    ///
    /// @param pattern the pattern
    /// @param arm the index of its arm
    /// @param guarded whether the arm has a guard
    record Row(BoundPattern pattern, int arm, boolean guarded) {}

    /// What a step of the build does: builds a node, or rewrites the matrix without one.
    private sealed interface Step permits Node, Rewritten {}

    /// The matrix rewritten by a step that needs no node.
    private record Rewritten(ClauseMatrix matrix) implements Step {}

    /// A node to build: the trees of `children` are built first, then given to `assembler`.
    private record Node(Assembler assembler, List<ClauseMatrix> children) implements Step {

        static Node leaf(DecisionTree tree) {
            return new Node(children -> tree, List.of());
        }
    }

    /// Makes a node from the trees of its children, in order.
    @FunctionalInterface
    private interface Assembler {
        DecisionTree assemble(List<DecisionTree> children);
    }

    /// A task of the build's own stack.
    private sealed interface Task permits Expand, Assemble {}

    /// Finds the node `matrix` begins with, and schedules its children.
    private record Expand(ClauseMatrix matrix) implements Task {}

    /// Assembles `node` from its children's trees, the last of which is on top of the stack of built trees.
    private record Assemble(Node node) implements Task {}
}
