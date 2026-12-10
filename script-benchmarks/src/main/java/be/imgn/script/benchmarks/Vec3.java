package be.imgn.script.benchmarks;

/// A vector of three `float`s as a game developer writes it in plain Java: a record whose methods return new records,
/// which the JIT scalarises when it inlines them. The Java baselines of the vector benchmarks use it, and the record
/// benchmarks map it to `vec3`, as its primary record. Its methods compute what the script's `vec3` operations
/// compute, operation for operation.
///
/// @param x the first component
/// @param y the second component
/// @param z the third component
public record Vec3(float x, float y, float z) {

    /// {@return the component-wise sum of this vector and `other`}
    ///
    /// @param other the vector to add
    public Vec3 plus(Vec3 other) {
        return new Vec3(x + other.x, y + other.y, z + other.z);
    }

    /// {@return the component-wise difference of this vector and `other`}
    ///
    /// @param other the vector to subtract
    public Vec3 minus(Vec3 other) {
        return new Vec3(x - other.x, y - other.y, z - other.z);
    }

    /// {@return this vector with each component multiplied by `factor`}
    ///
    /// @param factor the factor
    public Vec3 times(float factor) {
        return new Vec3(x * factor, y * factor, z * factor);
    }

    /// {@return the cross product of this vector and `other`}
    ///
    /// @param other the right operand
    public Vec3 cross(Vec3 other) {
        return new Vec3(y * other.z - z * other.y, z * other.x - x * other.z, x * other.y - y * other.x);
    }

    /// {@return the component-wise linear interpolation from this vector to `other` at `t`}
    ///
    /// @param other the vector at `t == 1`
    /// @param t the position between the two
    public Vec3 lerp(Vec3 other, float t) {
        return new Vec3(x + (other.x - x) * t, y + (other.y - y) * t, z + (other.z - z) * t);
    }

    /// {@return the length of this vector}
    public float length() {
        return (float) Math.sqrt(x * x + y * y + z * z);
    }

    /// {@return this vector divided by its length, or this vector if its length is zero}
    public Vec3 normalized() {
        var length = length();
        if (length == 0.0f) {
            return this;
        }
        return new Vec3(x / length, y / length, z / length);
    }
}
