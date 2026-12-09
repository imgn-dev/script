package be.imgn.script.testsuite;

import be.imgn.script.Vm;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.function.Consumer;
import java.util.function.IntBinaryOperator;
import java.util.function.IntPredicate;
import java.util.function.IntUnaryOperator;
import org.jspecify.annotations.Nullable;

/// The host functions the standard test engine can define for a test file (milestone 2 design 12.1), selected by
/// `// setup: function FIXTURE [as PATH]`. Each is a one-liner. Some are defined through a JDK functional interface
/// and the others through a method handle, so the suite runs both forms of `Vm.defineFunction`.
final class TestFixtures {

    private TestFixtures() {}

    /// Returns whether `name` is the name of a fixture.
    static boolean exists(String name) {
        return switch (name) {
            case "add", "half", "isEven", "greet", "log", "rollDie", "fail", "nullString" -> true;
            default -> false;
        };
    }

    /// Defines the fixture `name` in `vm` under `path`; `log` prints through `output`, and `rollDie(sides)` draws
    /// from `vm`'s generator, as `random.range(1, sides)` does.
    ///
    /// @throws IllegalArgumentException if `name` is not a fixture
    static void define(Vm vm, String name, String path, Consumer<String> output) {
        switch (name) {
            case "add" -> vm.defineFunction(path, IntBinaryOperator.class, Integer::sum);
            case "isEven" -> vm.defineFunction(path, IntPredicate.class, value -> value % 2 == 0);
            case "rollDie" ->
                vm.defineFunction(
                        path, IntUnaryOperator.class, sides -> vm.random().rangeI32(1, sides));
            case "fail" -> vm.defineFunction(path, Runnable.class, TestFixtures::fail);
            case "half" -> vm.defineFunction(path, handle("half", MethodType.methodType(float.class, float.class)));
            case "greet" -> vm.defineFunction(path, handle("greet", MethodType.methodType(String.class, String.class)));
            case "nullString" -> vm.defineFunction(path, handle("nullString", MethodType.methodType(String.class)));
            case "log" ->
                vm.defineFunction(
                        path,
                        handle("log", MethodType.methodType(void.class, Consumer.class, String.class))
                                .bindTo(output));
            default -> throw new IllegalArgumentException("no fixture named '" + name + "'");
        }
    }

    // The fixtures below are package-private, not private, because only their method handles use them.

    /// `half(f32) -> f32`.
    static float half(float value) {
        return value / 2;
    }

    /// `greet(string) -> string`.
    static String greet(String name) {
        return "Hello, " + name + "!";
    }

    /// `log(string)`: prints `log: ` and its argument.
    static void log(Consumer<String> output, String message) {
        output.accept("log: " + message);
    }

    /// `nullString() -> string`: returns `null`, which the VM turns into a trap.
    static @Nullable String nullString() {
        return null;
    }

    /// `fail()`: throws an exception, which the VM turns into a trap.
    private static void fail() {
        throw new IllegalStateException("the fixture 'fail' failed");
    }

    private static MethodHandle handle(String name, MethodType type) {
        try {
            return MethodHandles.lookup().findStatic(TestFixtures.class, name, type);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("missing fixture method " + name, exception);
        }
    }
}
