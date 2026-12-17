package be.imgn.script;

import be.imgn.script.internal.runtime.VmRuntime;
import be.imgn.script.internal.runtime.support.DeterministicRandom;

/// The random generator of a [Vm], returned by [Vm#random()]: the generator scripts draw from with
/// `random.nextI32`, `random.nextI64`, `random.nextF32` and `random.range`, so a host function such as a dice
/// roller draws from the same sequence.
///
/// ```java
/// vm.random().seed(1234);
/// vm.defineFunction("rollDie", IntUnaryOperator.class, sides -> vm.random().rangeI32(1, sides));
/// ```
///
/// The generator is deterministic: its results are a function of its seed and of the calls made on it, by scripts
/// and by the host, in order, the same on every machine and every Java release. It is PCG32 (PCG-XSH-RR with a
/// 64-bit state on PCG's default stream), with Lemire's method for bounded draws. A new VM's generator is seeded with
/// `0`. Scripts cannot seed it: seeding is the host's. A VM of an engine built with
/// [Engine.Builder#builtInRandom(boolean)] off has no generator, and [Vm#random()] throws.
///
/// The methods check their arguments and throw [IllegalArgumentException] where a script's call would trap with
/// [TrapKind#INVALID_ARGUMENT]. Like its VM, the generator is confined to one thread at a time.
///
/// @since 0.1.0
public final class VmRandom {

    private final DeterministicRandom generator;
    private final VmRuntime runtime;

    VmRandom(DeterministicRandom generator, VmRuntime runtime) {
        this.generator = generator;
        this.runtime = runtime;
    }

    /// Restarts the sequence from `seed`: every later result is the same as after any other call of `seed` with
    /// the same value.
    ///
    /// @param seed the seed; every `long` is valid
    /// @since 0.1.0
    public void seed(long seed) {
        runtime.requireUsable();
        generator.seed(seed);
    }

    /// Returns an `int` uniform in `0..bound` (from `0` inclusive to `bound` exclusive), like `random.nextI32(bound)`
    /// in a script.
    ///
    /// @param bound the number of possible results
    /// @return a value from `0` to `bound - 1`
    /// @throws IllegalArgumentException if `bound <= 0`
    /// @since 0.1.0
    public int nextI32(int bound) {
        runtime.requireUsable();
        if (bound <= 0) {
            throw new IllegalArgumentException("the bound must be positive: " + bound);
        }
        return generator.nextI32(bound);
    }

    /// Returns a `long` uniform in `0..bound` (from `0` inclusive to `bound` exclusive), like
    /// `random.nextI64(bound)` in a script. Each attempt takes two outputs of the generator, where
    /// [#nextI32(int)] takes one.
    ///
    /// @param bound the number of possible results
    /// @return a value from `0` to `bound - 1`
    /// @throws IllegalArgumentException if `bound <= 0`
    /// @since 0.1.0
    public long nextI64(long bound) {
        runtime.requireUsable();
        if (bound <= 0) {
            throw new IllegalArgumentException("the bound must be positive: " + bound);
        }
        return generator.nextI64(bound);
    }

    /// Returns a `float` uniform in `[0, 1)`, a multiple of 2⁻²⁴, like `random.nextF32()` in a script.
    ///
    /// @return a value at least `0` and less than `1`
    /// @since 0.1.0
    public float nextF32() {
        runtime.requireUsable();
        return generator.nextF32();
    }

    /// Returns an `int` uniform in `min..=max` (both inclusive), like `random.range(min, max)` on `i32` in a script:
    /// `rangeI32(1, 6)` rolls a six-sided die.
    ///
    /// @param min the smallest possible result
    /// @param max the largest possible result
    /// @return a value from `min` to `max`
    /// @throws IllegalArgumentException if `min > max`
    /// @since 0.1.0
    public int rangeI32(int min, int max) {
        runtime.requireUsable();
        if (min > max) {
            throw new IllegalArgumentException("the minimum " + min + " is greater than the maximum " + max);
        }
        return generator.rangeI32(min, max);
    }

    /// Returns a `long` uniform in `min..=max` (both inclusive), like `random.range(min, max)` on `i64` in a
    /// script. Each attempt takes two outputs of the generator, where [#rangeI32(int, int)] takes one.
    ///
    /// @param min the smallest possible result
    /// @param max the largest possible result
    /// @return a value from `min` to `max`
    /// @throws IllegalArgumentException if `min > max`
    /// @since 0.1.0
    public long rangeI64(long min, long max) {
        runtime.requireUsable();
        if (min > max) {
            throw new IllegalArgumentException("the minimum " + min + " is greater than the maximum " + max);
        }
        return generator.rangeI64(min, max);
    }

    /// Returns a `float` in `[min, max]`, like `random.range(min, max)` on `f32` in a script: `min + (max - min) *
    /// nextF32()` in `float` arithmetic, at most `max`.
    ///
    /// @param min the smallest possible result
    /// @param max the largest possible result
    /// @return a value from `min` to `max`
    /// @throws IllegalArgumentException unless `min <= max` and `max - min` is finite (so if either is NaN)
    /// @since 0.1.0
    public float rangeF32(float min, float max) {
        runtime.requireUsable();
        // False when either is NaN.
        var ordered = min <= max;
        if (!ordered) {
            throw new IllegalArgumentException("the minimum " + min + " is not at most the maximum " + max);
        }
        if (!Float.isFinite(max - min)) {
            throw new IllegalArgumentException(
                    "the range from " + min + " to " + max + " is too wide: its width is not a finite float");
        }
        return generator.rangeF32(min, max);
    }
}
