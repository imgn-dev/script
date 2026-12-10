package be.imgn.script.internal.semantics;

/// An operation of the built-in structs `vec2`, `vec3`, `vec4` and `quat` (milestone 4 design 6.1): one constant per
/// row of the design's table, and the text form. Its operands are listed in [BoundExpression.VectorOperation].
public enum VectorOperator {
    /// `a + b` on two vectors of one size.
    ADD,
    /// `a - b` on two vectors of one size.
    SUBTRACT,
    /// `a * b` on two vectors of one size: component by component.
    MULTIPLY,
    /// `a / b` on two vectors of one size: component by component.
    DIVIDE,
    /// `a * s`: a vector and an `f32`.
    SCALE,
    /// `s * a`: an `f32` and a vector.
    SCALE_LEFT,
    /// `a / s`: a vector and an `f32`.
    DIVIDE_SCALAR,
    /// `-a`: a vector or a `quat`.
    NEGATE,
    /// `a.dot(b)`.
    DOT,
    /// `a.cross(b)` on two `vec3`.
    CROSS,
    /// `a.lengthSquared()`.
    LENGTH_SQUARED,
    /// `a.length()`.
    LENGTH,
    /// `a.normalized()`.
    NORMALIZED,
    /// `a.distance(b)`.
    DISTANCE,
    /// `a.lerp(b, t)`.
    LERP,
    /// `quat.fromAxisAngle(axis, angle)`.
    FROM_AXIS_ANGLE,
    /// `q * r` on two `quat`: the Hamilton product.
    QUAT_MULTIPLY,
    /// `q.conjugate()`.
    CONJUGATE,
    /// `q.rotate(v)`.
    ROTATE,
    /// `q.slerp(r, t)`.
    SLERP,
    /// The text form of a vector or a `quat`, `vec3(1.0, 2.0, 3.0)`, which `print`, `string(...)` and interpolation
    /// give: a `string`.
    TEXT_FORM
}
