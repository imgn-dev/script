package be.imgn.script.internal.patterns;

import be.imgn.script.internal.semantics.BoundPattern;
import be.imgn.script.internal.semantics.Type;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.SequencedSet;
import org.jspecify.annotations.Nullable;

/// A matrix of patterns (Maranget, "Warnings for pattern matching", 2007): rows of pattern vectors over columns of
/// known types, the first column being the head.
///
/// Every matrix built from another charges the budget for the rows of the other it scanned and the cells it built,
/// its rows times its columns (milestone 4 design 4.6, "Budget"): a specialisation charges both, though it may have
/// no column left; a default matrix, which shares the tails of the rows it keeps and builds no cell, charges the
/// rows it scanned; an expansion of alternatives at the head builds at least a cell per row scanned, and charges
/// its cells. Alternatives are expanded lazily: a row is split into one row per alternative only when the
/// alternatives reach the head column.
/// Rows are never changed once built, so a default matrix shares the tails of its rows.
final class PatternMatrix {

    private final List<Type> columns;
    private final List<List<BoundPattern>> rows;

    PatternMatrix(List<Type> columns, List<List<BoundPattern>> rows) {
        this.columns = columns;
        this.rows = rows;
    }

    List<Type> columns() {
        return columns;
    }

    boolean hasNoRows() {
        return rows.isEmpty();
    }

    Type headType() {
        return columns.getFirst();
    }

    /// Returns this matrix with every row whose head is alternatives split into one row per alternative, in order.
    PatternMatrix withHeadAlternativesExpanded(PatternHeads heads, PatternBudget budget) {
        var current = this;
        while (current.hasHeadAlternatives(heads)) {
            current = current.expandHeadAlternatives(heads, budget);
        }
        return current;
    }

    private boolean hasHeadAlternatives(PatternHeads heads) {
        for (var row : rows) {
            if (heads.head(row.getFirst(), headType()) instanceof Head.Alternatives) {
                return true;
            }
        }
        return false;
    }

    private PatternMatrix expandHeadAlternatives(PatternHeads heads, PatternBudget budget) {
        var expanded = new ArrayList<List<BoundPattern>>();
        for (var row : rows) {
            if (heads.head(row.getFirst(), headType()) instanceof Head.Alternatives(var alternatives)) {
                for (var alternative : alternatives) {
                    expanded.add(replacingHead(row, List.of(alternative)));
                }
            } else {
                expanded.add(row);
            }
        }
        budget.charge((long) expanded.size() * columns.size());
        return new PatternMatrix(columns, expanded);
    }

    /// Returns the distinct constructors at the head of the rows, in the order of the rows. The matrix must have no
    /// alternatives at its head.
    SequencedSet<Constructor> headConstructors(PatternHeads heads) {
        var constructors = new LinkedHashSet<Constructor>();
        for (var row : rows) {
            if (heads.head(row.getFirst(), headType()) instanceof Head.Constructed(var constructor, var _)) {
                constructors.add(constructor);
            }
        }
        return constructors;
    }

    /// Returns the specialisation of this matrix by `constructor`: the rows whose head covers it or is a wildcard,
    /// with their head replaced by its argument patterns (wildcards for a wildcard). The matrix must have no
    /// alternatives at its head.
    PatternMatrix specialise(Constructor constructor, PatternHeads heads, Columns types, PatternBudget budget) {
        var headType = headType();
        var argumentTypes = types.argumentTypes(constructor, headType);
        var specialised = new ArrayList<List<BoundPattern>>();
        for (var row : rows) {
            var specialisedRow =
                    specialiseRow(row, constructor, argumentTypes.size(), heads.head(row.getFirst(), headType));
            if (specialisedRow != null) {
                specialised.add(specialisedRow);
            }
        }
        var specialisedColumns = new ArrayList<Type>(argumentTypes);
        specialisedColumns.addAll(columns.subList(1, columns.size()));
        budget.charge(rows.size() + (long) specialised.size() * specialisedColumns.size());
        return new PatternMatrix(specialisedColumns, specialised);
    }

    /// Returns the default matrix: the rows whose head is a wildcard, without their head. The matrix must have no
    /// alternatives at its head.
    PatternMatrix defaultMatrix(PatternHeads heads, PatternBudget budget) {
        var headType = headType();
        var remaining = new ArrayList<List<BoundPattern>>();
        for (var row : rows) {
            if (heads.head(row.getFirst(), headType) instanceof Head.Wildcard) {
                remaining.add(row.subList(1, row.size()));
            }
        }
        var remainingColumns = columns.subList(1, columns.size());
        budget.charge(rows.size());
        return new PatternMatrix(remainingColumns, remaining);
    }

    /// Returns `row`, whose head is `head`, specialised by `constructor` of `arity` arguments; or `null` if its
    /// head is a constructor that does not cover `constructor`.
    static @Nullable List<BoundPattern> specialiseRow(
            List<BoundPattern> row, Constructor constructor, int arity, Head head) {
        return switch (head) {
            case Head.Wildcard _ -> replacingHead(row, wildcards(arity));
            case Head.Constructed(var rowConstructor, var arguments) ->
                rowConstructor.covers(constructor) ? replacingHead(row, arguments) : null;
            case Head.Alternatives _ -> throw new IllegalStateException("alternatives must be expanded first");
        };
    }

    /// Returns `row` with its head replaced by `patterns`.
    static List<BoundPattern> replacingHead(List<BoundPattern> row, List<BoundPattern> patterns) {
        var replaced = new ArrayList<BoundPattern>(patterns.size() + row.size() - 1);
        replaced.addAll(patterns);
        replaced.addAll(row.subList(1, row.size()));
        return replaced;
    }

    private static List<BoundPattern> wildcards(int count) {
        var wildcards = new ArrayList<BoundPattern>(count);
        for (var index = 0; index < count; index++) {
            wildcards.add(PatternHeads.ANY);
        }
        return wildcards;
    }
}
