package be.imgn.script.internal.runtime;

import be.imgn.script.internal.runtime.support.BoolCell;
import be.imgn.script.internal.runtime.support.F32Cell;
import be.imgn.script.internal.runtime.support.I32Cell;
import be.imgn.script.internal.runtime.support.I64Cell;
import be.imgn.script.internal.runtime.support.ReferenceCell;
import be.imgn.script.internal.runtime.support.StringCell;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/// Writes the scalars of restored values into the cells of variables (milestone 7 design 10.1 phase 2), the
/// inverse of what a save reads of them: one cell per scalar of the variable's layout, in layout order. A scalar
/// is an `Integer` for an `i32`, a tag or an `int` pool slot, a `Boolean` for a `bool`, a `Float` for an `f32`,
/// or a reference.
final class RestoredCells {

    private RestoredCells() {}

    /// Writes `scalars` into `cells`, scalar `i` into cell `i`.
    ///
    /// @throws IllegalStateException if the counts differ, or a scalar does not fit its cell, which a value
    ///     built for the variable's current type never causes
    static void write(List<?> cells, @Nullable Object[] scalars) {
        if (cells.size() != scalars.length) {
            throw new IllegalStateException(
                    "a value of " + scalars.length + " scalars cannot fill " + cells.size() + " cells");
        }
        for (var index = 0; index < scalars.length; index++) {
            write(cells.get(index), scalars[index]);
        }
    }

    /// Writes `scalar` into `cell`.
    static void write(Object cell, @Nullable Object scalar) {
        switch (cell) {
            case I32Cell i32 -> i32.set(intOf(scalar));
            case BoolCell bool -> bool.set(intOf(scalar) != 0);
            case F32Cell f32 -> f32.set((Float) Objects.requireNonNull(scalar, "an f32 scalar"));
            case I64Cell i64 -> i64.set((Long) Objects.requireNonNull(scalar, "an i64 scalar"));
            case StringCell string -> string.set((String) Objects.requireNonNull(scalar, "a string scalar"));
            case ReferenceCell reference -> reference.set(scalar);
            default ->
                throw new IllegalStateException("not a cell: " + cell.getClass().getName());
        }
    }

    private static int intOf(@Nullable Object scalar) {
        return switch (scalar) {
            case Integer integer -> integer;
            case Boolean bool -> bool ? 1 : 0;
            // A tag, which a method returns as a `byte`.
            case Byte tag -> tag;
            case null, default -> throw new IllegalStateException("not an int scalar: " + scalar);
        };
    }
}
