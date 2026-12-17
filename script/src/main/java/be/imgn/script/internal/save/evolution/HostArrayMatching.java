package be.imgn.script.internal.save.evolution;

import static java.util.Objects.requireNonNull;

import be.imgn.script.HostColumn;
import be.imgn.script.Mismatch;
import be.imgn.script.internal.save.SlotProvider;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// Matches the saved host arrays to the engine's (milestone 7 design K8, 9.2): each must be declared, opted in to
/// saves, and bound to arrays at least as long as its saved length, and each saved column must be a column of the
/// current element type, of the same kind or an `i32` column where the current one is `i64`, whose values widen;
/// otherwise a [Mismatch.HostArrayMismatch], which `drop` answers by leaving the host's contents. Checked before
/// any value is built, so that a restore never writes past the arrays the host bound.
final class HostArrayMatching {

    private static final Set<Answer.Kind> DROP = Set.of(Answer.Kind.DROP);

    private final SaveSkeleton skeleton;
    private final SlotProvider provider;
    private final MigrationLog log;

    HostArrayMatching(SaveSkeleton skeleton, SlotProvider provider, MigrationLog log) {
        this.skeleton = skeleton;
        this.provider = provider;
        this.log = log;
    }

    /// Returns the contents of the saved host arrays that are kept, in saved order.
    List<DetachedState.HostArrayValues> match() {
        var kept = new ArrayList<DetachedState.HostArrayValues>();
        for (var saved : skeleton.hostArrays()) {
            var current = provider.hostArray(saved.name());
            var reason = reasonOf(saved, current);
            if (reason == null) {
                var currentColumns = requireNonNull(current).columns();
                var columns = new ArrayList<DetachedState.HostColumnValues>();
                for (var column : saved.columns()) {
                    var currentColumn = requireNonNull(columnNamed(currentColumns, column.name()));
                    columns.add(new DetachedState.HostColumnValues(
                            column.name(), valuesFor(column.values(), currentColumn.arrayClass())));
                }
                kept.add(new DetachedState.HostArrayValues(saved.name(), saved.length(), columns));
            } else {
                log.ask(new Mismatch.HostArrayMismatch(saved.name(), reason), DROP);
            }
        }
        return kept;
    }

    private static @Nullable String reasonOf(SaveSkeleton.HostArray saved, SlotProvider.@Nullable HostArray current) {
        if (current == null) {
            return "the engine declares no such host array";
        }
        if (!current.saved()) {
            return "the engine does not save it";
        }
        if (current.boundLength() < saved.length()) {
            return "it is bound to arrays of " + current.boundLength() + " elements, fewer than the " + saved.length()
                    + " saved";
        }
        return columnReason(saved, current);
    }

    /// Returns why a saved column has no current column of its name and kind, or `null`.
    private static @Nullable String columnReason(SaveSkeleton.HostArray saved, SlotProvider.HostArray current) {
        for (var column : saved.columns()) {
            var currentColumn = columnNamed(current.columns(), column.name());
            if (currentColumn == null) {
                return "the current element type has no column '" + column.name() + "'";
            }
            if (!isRestorable(column.values().getClass(), currentColumn.arrayClass())) {
                return "column '" + column.name() + "' is now of another kind";
            }
        }
        return null;
    }

    /// Returns whether a saved column of `savedClass` restores into a column of `currentClass`: one of the same
    /// kind, or an `i32` column into an `i64` one, which widens each value, as a saved `i32` value does.
    private static boolean isRestorable(Class<?> savedClass, Class<?> currentClass) {
        return savedClass == currentClass || (savedClass == int[].class && currentClass == long[].class);
    }

    /// Returns the saved `values` as the column of `currentClass` holds them: widened from `int` to `long`, or as
    /// they are.
    private static Object valuesFor(Object values, Class<?> currentClass) {
        if (values instanceof int[] ints && currentClass == long[].class) {
            var longs = new long[ints.length];
            for (var index = 0; index < ints.length; index++) {
                longs[index] = ints[index];
            }
            return longs;
        }
        return values;
    }

    private static @Nullable HostColumn columnNamed(List<HostColumn> columns, String name) {
        for (var column : columns) {
            if (column.name().equals(name)) {
                return column;
            }
        }
        return null;
    }
}
