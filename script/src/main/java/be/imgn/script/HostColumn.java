package be.imgn.script;

import static java.util.Objects.requireNonNull;

/// One column of a [HostArray]: the array of one scalar of its elements, which the host binds with
/// [HostArray#bind(int, Object...)].
///
/// @param name the scalar's path in the element type, its parts joined with `.` (`position.x`, `alive`), or `value`
///     for a host array of `i32`, `i64`, `f32` or `bool`
/// @param arrayClass the class of the column's arrays: `int[].class`, `long[].class`, `float[].class` or
///     `boolean[].class`
/// @since 0.1.0
public record HostColumn(String name, Class<?> arrayClass) {

    /// Creates a column.
    ///
    /// @throws NullPointerException if an argument is `null`
    /// @since 0.1.0
    public HostColumn {
        requireNonNull(name, "name");
        requireNonNull(arrayClass, "arrayClass");
    }
}
