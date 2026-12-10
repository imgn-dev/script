package be.imgn.script.internal.patterns;

import be.imgn.script.internal.java.DeclaredClass;
import be.imgn.script.internal.semantics.BoundPattern;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.Type;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.SequencedSet;
import java.util.function.Function;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/// The clause matrix of the decision-tree builder (Maranget, "Compiling pattern matching to good decision trees",
/// 2008): rows of patterns over columns, each column a position of the scrutinee, each row an arm (or one of its
/// alternatives) with the bindings its patterns made so far.
///
/// Unlike the [PatternMatrix] of the usefulness check, any column can be tested, not only the first: a column is
/// replaced in place by its argument columns, so the columns stay in the order of the scrutinee's positions. Every
/// matrix built charges the budget for the rows it scanned and the cells it built, its rows times its columns
/// (milestone 4 design 4.6, "Budget"), so that tests the tree repeats on several paths count, and so does the
/// specialisation of a long column by each of its many constructors.
final class ClauseMatrix {

    private final List<Column> columns;
    private final List<Clause> clauses;

    ClauseMatrix(List<Column> columns, List<Clause> clauses) {
        this.columns = columns;
        this.clauses = clauses;
    }

    List<Column> columns() {
        return columns;
    }

    List<Clause> clauses() {
        return clauses;
    }

    /// Returns what the pattern of `clause` in column `column` is at its head.
    Head head(Clause clause, int column, PatternHeads heads) {
        return heads.head(clause.patterns().get(column), columns.get(column).type());
    }

    /// Returns whether some row has alternatives in column `column`.
    boolean hasAlternatives(int column, PatternHeads heads) {
        for (var clause : clauses) {
            if (head(clause, column, heads) instanceof Head.Alternatives) {
                return true;
            }
        }
        return false;
    }

    /// Returns this matrix with each row whose pattern in column `column` is alternatives split into one row per
    /// alternative, in order, once.
    ClauseMatrix expandAlternatives(int column, PatternHeads heads, PatternBudget budget) {
        var expanded = new ArrayList<Clause>();
        for (var clause : clauses) {
            if (head(clause, column, heads) instanceof Head.Alternatives(var alternatives)) {
                for (var alternative : alternatives) {
                    expanded.add(clause.replacing(column, List.of(alternative), List.of()));
                }
            } else {
                expanded.add(clause);
            }
        }
        return chargedFor(columns, expanded, budget);
    }

    /// Returns the distinct constructors at the head of column `column`, in the order of the rows. The column must
    /// have no alternatives.
    SequencedSet<Constructor> constructors(int column, PatternHeads heads) {
        var constructors = new LinkedHashSet<Constructor>();
        for (var clause : clauses) {
            if (head(clause, column, heads) instanceof Head.Constructed(var constructor, var _)) {
                constructors.add(constructor);
            }
        }
        return constructors;
    }

    /// Returns the rows for the values of column `column` that `constructor` builds: the rows whose pattern there is
    /// a wildcard, or a constructor that `covers` accepts, the column replaced by `arguments`, the columns of the
    /// constructor's arguments. The column must have no alternatives.
    ClauseMatrix specialise(
            int column,
            List<Column> arguments,
            Predicate<Constructor> covers,
            PatternHeads heads,
            PatternBudget budget) {
        var occurrence = columns.get(column).occurrence();
        var specialised = new ArrayList<Clause>();
        for (var clause : clauses) {
            var pattern = clause.patterns().get(column);
            switch (head(clause, column, heads)) {
                case Head.Wildcard _ ->
                    specialised.add(clause.replacing(
                            column, wildcards(arguments.size()), bindingOf(pattern, occurrence, null)));
                case Head.Constructed(var rowConstructor, var rowArguments)
                when covers.test(rowConstructor) -> {
                    // A pattern that is its own argument (a non-null pattern on a nullable column) is not consumed.
                    var consumed = !rowArguments.contains(pattern);
                    var bindings = consumed ? bindingOf(pattern, occurrence, null) : List.<BindingSource>of();
                    specialised.add(clause.replacing(column, rowArguments, bindings));
                }
                default -> {
                    // A constructor that does not match these values.
                }
            }
        }
        return chargedFor(replacingColumn(column, arguments), specialised, budget);
    }

    /// Returns the rows for the values of column `column` that no constructor of the column builds: those whose
    /// pattern there is a wildcard, without the column. The column must have no alternatives.
    ClauseMatrix defaultMatrix(int column, PatternHeads heads, PatternBudget budget) {
        return specialise(column, List.of(), constructor -> false, heads, budget);
    }

    /// Returns the rows on one path of a binary test of column `column`, which stays: `fate` says, for each row
    /// whose pattern there is a constructor, whether the test settles it (the row stays without its test), rules it
    /// out (the row is dropped), or neither (the row keeps its test). Rows whose pattern is a wildcard stay. The
    /// column's state becomes `cells`.
    ClauseMatrix tested(
            int column,
            Function<Constructor, Fate> fate,
            @Nullable CellState cells,
            PatternHeads heads,
            PatternBudget budget) {
        var occurrence = columns.get(column).occurrence();
        var kept = new ArrayList<Clause>();
        for (var clause : clauses) {
            var pattern = clause.patterns().get(column);
            if (!(head(clause, column, heads) instanceof Head.Constructed(var constructor, var _))) {
                kept.add(clause);
                continue;
            }
            var rowFate = fate.apply(constructor);
            if (rowFate == Fate.KEEP) {
                kept.add(clause);
            } else if (rowFate == Fate.SETTLED) {
                var cast = constructor instanceof Constructor.Cell(var cls) ? cls : null;
                var bindings = bindingOf(pattern, occurrence, cast);
                kept.add(clause.replacing(column, List.of(PatternHeads.ANY), bindings));
            }
        }
        var newColumns = new ArrayList<>(columns);
        newColumns.set(column, columns.get(column).withCells(cells));
        return chargedFor(newColumns, kept, budget);
    }

    /// Returns the rows after the first, but those of the first's arm: what a failed guard goes on with, since an
    /// arm's guard runs at most once.
    ClauseMatrix afterGuard(PatternBudget budget) {
        var arm = clauses.getFirst().arm();
        var remaining = new ArrayList<Clause>();
        for (var clause : clauses.subList(1, clauses.size())) {
            if (clause.arm() != arm) {
                remaining.add(clause);
            }
        }
        return chargedFor(columns, remaining, budget);
    }

    /// Returns the bindings of the first row, whose patterns are all wildcards: those it made so far, then those of
    /// its patterns, in column order.
    List<BindingSource> firstRowBindings() {
        var first = clauses.getFirst();
        var bindings = new ArrayList<>(first.bindings());
        for (var column = 0; column < columns.size(); column++) {
            bindings.addAll(
                    bindingOf(first.patterns().get(column), columns.get(column).occurrence(), null));
        }
        return bindings;
    }

    /// Returns the binding `pattern` makes itself at `occurrence`, cast to `cast`, if it binds a name.
    private static List<BindingSource> bindingOf(
            BoundPattern pattern, Occurrence occurrence, @Nullable DeclaredClass cast) {
        var local = bindingOf(pattern);
        return local == null ? List.of() : List.of(new BindingSource(local, occurrence, cast));
    }

    private static @Nullable LocalVariable bindingOf(BoundPattern pattern) {
        return switch (pattern) {
            case BoundPattern.Binding binding -> binding.local();
            case BoundPattern.TypeTest test -> test.binding();
            case BoundPattern.NonNullString test -> test.binding();
            default -> null;
        };
    }

    private List<Column> replacingColumn(int column, List<Column> replacements) {
        var replaced = new ArrayList<Column>(columns.size() - 1 + replacements.size());
        replaced.addAll(columns.subList(0, column));
        replaced.addAll(replacements);
        replaced.addAll(columns.subList(column + 1, columns.size()));
        return replaced;
    }

    /// Returns the matrix of `newColumns` and `newClauses`, built from this one, after charging the rows of this one
    /// it scanned and the cells it built: a matrix of no column, such as the specialisation of the last column by a
    /// literal, still scanned every row.
    private ClauseMatrix chargedFor(List<Column> newColumns, List<Clause> newClauses, PatternBudget budget) {
        budget.charge(clauses.size() + (long) newClauses.size() * newColumns.size());
        return new ClauseMatrix(List.copyOf(newColumns), List.copyOf(newClauses));
    }

    private static List<BoundPattern> wildcards(int count) {
        var wildcards = new ArrayList<BoundPattern>(count);
        for (var index = 0; index < count; index++) {
            wildcards.add(PatternHeads.ANY);
        }
        return wildcards;
    }

    /// What a binary test does to a row that tests its column.
    enum Fate {
        /// The test leaves the row's own test open: the row keeps it.
        KEEP,

        /// The test establishes the row's: the row stays, without its test.
        SETTLED,

        /// The test rules the row's out: the row is dropped.
        RULED_OUT
    }

    /// A column: a position of the scrutinee and the type of its values.
    ///
    /// @param cells for a column of a Java class, the cells its values may still be in once [DecisionTreeBuilder]
    ///     has computed them; `null` before, and for any other column
    record Column(
            Type type, Occurrence occurrence, @Nullable CellState cells) {

        Column withCells(@Nullable CellState newCells) {
            return new Column(type, occurrence, newCells);
        }
    }

    /// The cells of a column of a Java class ([ClassCells]), and those of them that the tests on the path so far
    /// leave possible: never empty on a path some value takes.
    ///
    /// @param cells the column's cells
    /// @param remaining the classes of the cells still possible, in the order of the cells
    record CellState(ClassCells.Cells cells, List<DeclaredClass> remaining) {

        CellState {
            remaining = List.copyOf(remaining);
        }
    }

    /// A row: the patterns of an arm, or of one of its alternatives, for the columns.
    ///
    /// @param patterns a pattern per column
    /// @param arm the index of the arm
    /// @param guarded whether the arm has a guard
    /// @param bindings the bindings its patterns made in the columns tested so far
    record Clause(List<BoundPattern> patterns, int arm, boolean guarded, List<BindingSource> bindings) {

        Clause {
            patterns = List.copyOf(patterns);
            bindings = List.copyOf(bindings);
        }

        /// Returns this row with its pattern in column `column` replaced by `replacements` and `newBindings` added.
        Clause replacing(int column, List<BoundPattern> replacements, List<BindingSource> newBindings) {
            var replaced = new ArrayList<BoundPattern>(patterns.size() - 1 + replacements.size());
            replaced.addAll(patterns.subList(0, column));
            replaced.addAll(replacements);
            replaced.addAll(patterns.subList(column + 1, patterns.size()));
            var allBindings = bindings;
            if (!newBindings.isEmpty()) {
                allBindings = new ArrayList<>(bindings);
                allBindings.addAll(newBindings);
            }
            return new Clause(replaced, arm, guarded, allBindings);
        }
    }
}
