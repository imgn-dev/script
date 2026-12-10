package be.imgn.script.internal.runtime.support;

/// `normalized()` of the built-in structs (milestone 4 design 6.2, 7.9), which branches, so generated code calls it
/// rather than expanding it inline. Each method takes the VM's return registers first and returns its result as a
/// script function returns a compound value (design 7.4): the first component as its JVM result, the others in the
/// `float` registers 0, 1 and 2, in order.
///
/// The arithmetic is design 6.2's, operation by operation: `float` operations, each rounded once and never fused,
/// sums associated to the left, and [DeterministicMath#sqrt(float)], so the results have the same bits on every
/// JVM. With `l` the length, `sqrt(x * x + y * y + ...)`, a vector of length zero is returned unchanged, and any
/// other is each component divided by `l`, a NaN or infinite `l` included.
public final class VectorMath {

    private VectorMath() {}

    /// `normalized()` of a `vec2`.
    public static float normalized2(ReturnRegisters registers, float x, float y) {
        var length = DeterministicMath.sqrt(x * x + y * y);
        if (length == 0) {
            registers.setFloat(0, y);
            return x;
        }
        registers.setFloat(0, y / length);
        return x / length;
    }

    /// `normalized()` of a `vec3`.
    public static float normalized3(ReturnRegisters registers, float x, float y, float z) {
        var length = DeterministicMath.sqrt(x * x + y * y + z * z);
        if (length == 0) {
            registers.setFloat(0, y);
            registers.setFloat(1, z);
            return x;
        }
        registers.setFloat(0, y / length);
        registers.setFloat(1, z / length);
        return x / length;
    }

    /// `normalized()` of a `vec4` or a `quat`.
    public static float normalized4(ReturnRegisters registers, float x, float y, float z, float w) {
        var length = DeterministicMath.sqrt(x * x + y * y + z * z + w * w);
        if (length == 0) {
            registers.setFloat(0, y);
            registers.setFloat(1, z);
            registers.setFloat(2, w);
            return x;
        }
        registers.setFloat(0, y / length);
        registers.setFloat(1, z / length);
        registers.setFloat(2, w / length);
        return x / length;
    }
}
