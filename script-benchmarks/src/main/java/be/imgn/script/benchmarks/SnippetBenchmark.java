package be.imgn.script.benchmarks;

import be.imgn.script.CompiledSnippet;
import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import be.imgn.script.Vm;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.IntUnaryOperator;
import org.jspecify.annotations.Nullable;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

/// Dialogue conditions as snippets, such as `dice.roll(20) + character.current.MOD >= 12`: the first evaluation of a
/// new text (compile, define the class, run once) in a warmed-up VM and in a fresh JVM, the same without the compile,
/// done off the measurement as a host would do it off-thread, then calls of a cached handle and `Vm.evaluate` of a
/// cached text, against the same condition written in Java.
///
/// The benchmarks take their state as parameters, and the class is no state of its own: the fresh JVM's benchmark
/// must find the compiler unused when it starts, so no state of another benchmark may compile a snippet in its fork.
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
public class SnippetBenchmark {

    private static final String CONDITION = "dice.roll(20) + character.current.MOD >= 12";

    private static final int SIDES = 20;
    private static final int THRESHOLD = 12;
    private static final int MODIFIER = 3;

    /// A new text per invocation, so that neither cache has it: after the first thousand, the caches are full and
    /// each new snippet evicts the oldest, which is the steady state of a host evaluating many one-off conditions.
    /// The JIT needs about ten thousand compilations to settle on the compiler's code, hence the long warm-up.
    @Benchmark
    @BenchmarkMode(Mode.SingleShotTime)
    @Warmup(iterations = 15000)
    @Measurement(iterations = 10000)
    public boolean coldInWarmVm(ColdTexts state) {
        return state.vm().snippet(state.nextText(), BooleanSupplier.class).getAsBoolean();
    }

    /// The first snippet of a JVM, once its first VM exists: the compiler has run only in the runtime's warm-up,
    /// mostly interpreted. One measurement per fork.
    @Benchmark
    @BenchmarkMode(Mode.SingleShotTime)
    @Warmup(iterations = 0)
    @Measurement(iterations = 1)
    @Fork(30)
    public boolean coldInFreshJvm(ConditionVm state) {
        return state.vm().snippet(CONDITION, BooleanSupplier.class).getAsBoolean();
    }

    /// The on-thread part of a new snippet compiled off-thread (milestone 9 design 8): `vm.snippet` of a snippet
    /// `engine.compileSnippet` compiled before the invocation, which installs it, and its first call, in a
    /// warmed-up VM. A new text per invocation, as in [#coldInWarmVm(ColdTexts)].
    @Benchmark
    @BenchmarkMode(Mode.SingleShotTime)
    @Warmup(iterations = 15000)
    @Measurement(iterations = 10000)
    public boolean coldInstallOnly(PrecompiledTexts state) {
        return state.vm().snippet(state.compiled(), BooleanSupplier.class).getAsBoolean();
    }

    /// The same in a fresh JVM, once its first VM exists: the snippet is compiled before the measurement, and its
    /// installation and first call run code the JIT has not optimised yet. One measurement per fork.
    @Benchmark
    @BenchmarkMode(Mode.SingleShotTime)
    @Warmup(iterations = 0)
    @Measurement(iterations = 1)
    @Fork(20)
    public boolean coldInstallOnlyFreshJvm(PrecompiledCondition state) {
        return state.vm().snippet(state.compiled(), BooleanSupplier.class).getAsBoolean();
    }

    /// A call of a handle whose snippet is installed.
    @Benchmark
    @BenchmarkMode(Mode.AverageTime)
    @OutputTimeUnit(TimeUnit.NANOSECONDS)
    public boolean cachedHandle(CachedCondition state) {
        return state.handle().getAsBoolean();
    }

    /// `Vm.evaluate` of a text the VM's cache holds: a lookup, the call, and the boxed result.
    @Benchmark
    @BenchmarkMode(Mode.AverageTime)
    @OutputTimeUnit(TimeUnit.NANOSECONDS)
    public @Nullable Object cachedEvaluate(CachedCondition state) {
        return state.vm().evaluate(CONDITION);
    }

    /// The condition written in Java, rolling through the same host function.
    @Benchmark
    @BenchmarkMode(Mode.AverageTime)
    @OutputTimeUnit(TimeUnit.NANOSECONDS)
    public boolean javaCondition(CachedCondition state) {
        return state.roll().applyAsInt(SIDES) + state.modifier() >= THRESHOLD;
    }

    /// A VM with the globals of the condition: a read-only `character.current.MOD` and a host function
    /// `dice.roll(sides)` drawing from the VM's generator.
    @State(Scope.Benchmark)
    public static class ConditionVm {

        private final Engine engine = Scripts.builder().build();

        private final Vm vm;

        private final IntUnaryOperator roll;

        private final int modifier = MODIFIER;

        /// Creates the engine and the VM: in a fresh JVM, this runs the runtime's warm-up.
        public ConditionVm() {
            vm = engine.newVm(_ -> {});
            var random = vm.random();
            roll = sides -> random.rangeI32(1, sides);
            vm.defineReadOnlyVariable("character.current.MOD", ScriptType.I32, MODIFIER);
            vm.defineFunction("dice.roll", IntUnaryOperator.class, roll);
        }

        final Engine engine() {
            return engine;
        }

        final Vm vm() {
            return vm;
        }

        final IntUnaryOperator roll() {
            return roll;
        }

        final int modifier() {
            return modifier;
        }
    }

    /// The VM, with a counter that makes each text new.
    @State(Scope.Benchmark)
    public static class ColdTexts extends ConditionVm {

        private int count;

        String nextText() {
            count++;
            return "dice.roll(20) + character.current.MOD + " + count + " >= 12";
        }
    }

    /// The VM, with a new text compiled by the engine before each invocation.
    @State(Scope.Benchmark)
    public static class PrecompiledTexts extends ColdTexts {

        private @Nullable CompiledSnippet compiled;

        /// Compiles the next text, off the measurement.
        @Setup(Level.Invocation)
        public void compileNext() {
            compiled = engine().compileSnippet(nextText(), ScriptType.BOOL, vm().definitions());
        }

        CompiledSnippet compiled() {
            return Objects.requireNonNull(compiled, "compiled before each invocation");
        }
    }

    /// The VM, with the condition compiled by the engine.
    @State(Scope.Benchmark)
    public static class PrecompiledCondition extends ConditionVm {

        private final CompiledSnippet compiled =
                engine().compileSnippet(CONDITION, ScriptType.BOOL, vm().definitions());

        CompiledSnippet compiled() {
            return compiled;
        }
    }

    /// The VM, with a handle on the condition and the condition evaluated once, so that both are cached.
    @State(Scope.Benchmark)
    public static class CachedCondition extends ConditionVm {

        private final BooleanSupplier handle;

        /// Compiles the condition for the handle and for `evaluate`.
        public CachedCondition() {
            handle = vm().snippet(CONDITION, BooleanSupplier.class);
            vm().evaluate(CONDITION);
        }

        BooleanSupplier handle() {
            return handle;
        }
    }
}
