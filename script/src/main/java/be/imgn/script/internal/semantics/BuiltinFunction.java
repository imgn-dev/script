package be.imgn.script.internal.semantics;

import be.imgn.script.internal.runtime.CompilerRuntime.RuntimeMember;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// A built-in callable: a method or property of a built-in type (`x.isNaN()`, `s.length`), or a function of a
/// namespace (`math.sqrt(x)`).
///
/// @param name its name in scripts
/// @param receiverType the type of the value it is called on, or `null` for a function of a namespace
/// @param parameterTypes the types of its arguments, after the receiver
/// @param resultType the type of its result
/// @param property whether it is used without parentheses (`s.length`) rather than called
/// @param compilation how the code generator compiles a call of it
public record BuiltinFunction(
        String name,
        @Nullable Type receiverType,
        List<Type> parameterTypes,
        Type resultType,
        boolean property,
        Compilation compilation) {

    public BuiltinFunction {
        parameterTypes = List.copyOf(parameterTypes);
    }

    /// How a call of a built-in compiles: the receiver, if any, and the arguments are on the stack first.
    public sealed interface Compilation permits Helper, ArrayHelper, GeneratorMethod, CompoundHelper, Inline {}

    /// A call of an allowlisted method: a static helper, or an instance method of the receiver.
    public record Helper(RuntimeMember member) implements Compilation {}

    /// A call of an allowlisted instance method of the VM's random generator (`random.nextI32(bound)`): the
    /// generator, a linkage entry of the unit, is pushed before the arguments, as the method's receiver.
    public record GeneratorMethod(RuntimeMember member) implements Compilation {}

    /// A call of a static helper that returns a compound value as a script function does (milestone 4 design 7.4,
    /// 7.9): the VM's return registers, a linkage entry of the unit, are pushed before the arguments, as its first
    /// argument; it returns the first scalar and writes the others in the registers, which the caller reads right
    /// after the call.
    public record CompoundHelper(RuntimeMember member) implements Compilation {}

    /// A call of a static helper that takes the arguments, all strings, as one `String[]`.
    public record ArrayHelper(RuntimeMember member) implements Compilation {}

    /// A short instruction sequence emitted in place of a call.
    public enum Inline implements Compilation {
        /// `x.isNaN()`: `x != x`, computed as `fcmpl` of `x` with itself, which is -1 for NaN and 0 otherwise,
        /// negated.
        IS_NAN,
        /// `i32.wrap(x)`: `l2i`, which keeps the low 32 bits of the `i64`.
        LONG_LOW_BITS,
        /// `f32.fromDouble(e)`: `d2f`, which rounds the Java `double` to the nearest `f32`.
        DOUBLE_TO_NEAREST_F32,
        /// `i32.fromShort(e)`, `i32.fromByte(e)` and `i32.fromChar(e)`: nothing, since the JVM already holds a Java
        /// `short`, `byte` or `char` as an `int`.
        INT_UNCHANGED,
        /// `math.wrappingAdd(a, b)` on `i32`: `iadd`, which keeps the low 32 bits of the sum.
        INT_WRAPPING_ADD,
        /// `math.wrappingSub(a, b)` on `i32`: `isub`.
        INT_WRAPPING_SUBTRACT,
        /// `math.wrappingMul(a, b)` on `i32`: `imul`.
        INT_WRAPPING_MULTIPLY,
        /// `math.wrappingNeg(a)` on `i32`: `ineg`, which leaves `i32.min` as it is.
        INT_WRAPPING_NEGATE,
        /// `math.wrappingAdd(a, b)` on `i64`: `ladd`, which keeps the low 64 bits of the sum.
        LONG_WRAPPING_ADD,
        /// `math.wrappingSub(a, b)` on `i64`: `lsub`.
        LONG_WRAPPING_SUBTRACT,
        /// `math.wrappingMul(a, b)` on `i64`: `lmul`.
        LONG_WRAPPING_MULTIPLY,
        /// `math.wrappingNeg(a)` on `i64`: `lneg`, which leaves `i64.min` as it is.
        LONG_WRAPPING_NEGATE
    }
}
