package be.imgn.script.testsuite;

import be.imgn.script.CallbackFixtures;
import be.imgn.script.HostFunctionException;
import be.imgn.script.Vm;
import be.imgn.script.internal.runtime.VmInvariants;
import be.imgn.script.testsuite.fixtures.Counter;
import be.imgn.script.testsuite.fixtures.Entity;
import be.imgn.script.testsuite.fixtures.Failing;
import be.imgn.script.testsuite.fixtures.Hero;
import be.imgn.script.testsuite.fixtures.Named;
import be.imgn.script.testsuite.fixtures.Position;
import be.imgn.script.testsuite.fixtures.Probe;
import be.imgn.script.testsuite.fixtures.Stats;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.IntBinaryOperator;
import java.util.function.IntConsumer;
import java.util.function.IntPredicate;
import java.util.function.IntUnaryOperator;
import org.jspecify.annotations.Nullable;

/// The host functions the test engines can define for a test file (milestone 2 design 12.1), selected by
/// `// setup: function FIXTURE [as PATH]`. Each is a one-liner. Some are defined through a JDK functional interface
/// and the others through a method handle, so the suite runs both forms of `Vm.defineFunction`. Those that take or
/// return objects use the fixture classes of [FixtureClasses].
final class TestFixtures {

    /// The fixtures defined through a method handle of the static method of their name, with its type.
    private static final Map<String, MethodType> STATIC_FIXTURES = Map.ofEntries(
            Map.entry("half", MethodType.methodType(float.class, float.class)),
            Map.entry("greet", MethodType.methodType(String.class, String.class)),
            Map.entry("requireMonster", MethodType.methodType(void.class, String.class)),
            Map.entry("sumAll", MethodType.methodType(int.class, int[].class)),
            Map.entry("joinAll", MethodType.methodType(String.class, String[].class)),
            Map.entry("nullString", MethodType.methodType(String.class)),
            Map.entry("newCounter", MethodType.methodType(Counter.class, int.class)),
            Map.entry("counterValue", MethodType.methodType(int.class, Counter.class)),
            Map.entry("incremented", MethodType.methodType(Counter.class, Counter.class)),
            Map.entry("describe", MethodType.methodType(String.class, Entity.class)),
            Map.entry("nameOf", MethodType.methodType(String.class, Named.class)),
            Map.entry("nullHero", MethodType.methodType(Hero.class)),
            Map.entry("probeReceive", MethodType.methodType(void.class, Probe.class, String.class)),
            Map.entry("probeReceived", MethodType.methodType(String.class, Probe.class)),
            Map.entry("spawnPoint", MethodType.methodType(Position.class)),
            Map.entry("offset", MethodType.methodType(Position.class, Position.class, float.class)),
            Map.entry("nullPosition", MethodType.methodType(Position.class)),
            Map.entry("statsOf", MethodType.methodType(Stats.class, int.class)),
            Map.entry("callTwice", MethodType.methodType(void.class, CallbackFixtures.Callback.class)));

    /// The fixtures defined through a method handle of the static method of their name, bound to the VM, with its
    /// type.
    private static final Map<String, MethodType> VM_FIXTURES = Map.of(
            "advance", MethodType.methodType(void.class, Vm.class, float.class),
            "spawnText", MethodType.methodType(String.class, Vm.class),
            "callingBack", MethodType.methodType(Failing.class, Vm.class));

    /// The prefix of the fixtures that change the host arrays a file binds.
    private static final String HOST_ARRAYS_PREFIX = "hostArrays.";

    private TestFixtures() {}

    /// Returns whether `name` is the name of a fixture.
    static boolean exists(String name) {
        return switch (name) {
            case "add", "isEven", "log", "rollDie", "fail", "resetSpawn", "check" -> true;
            case "hostArrays.setLength", "hostArrays.rebind", "hostArrays.setX" -> true;
            default -> STATIC_FIXTURES.containsKey(name) || VM_FIXTURES.containsKey(name);
        };
    }

    /// Defines the fixture `name` in `vm` under `path`; `log` prints through `output`, `rollDie(sides)` draws from
    /// `vm`'s generator, as `random.range(1, sides)` does, `callingBack` calls back into `vm`, `resetSpawn`
    /// sets one of `vm`'s global variables, `spawnText` reads one, `advance(seconds)` advances `vm`, and `check`
    /// runs [VmInvariants#checkMidCall(Vm)] on `vm` from inside the script calling it; `hostArrays.setLength(i32)`,
    /// `hostArrays.rebind()` and `hostArrays.setX(i32, f32)` change the host arrays the file binds through
    /// `hostArrays` ([BoundHostArrays]).
    ///
    /// @throws IllegalArgumentException if `name` is not a fixture
    static void define(Vm vm, String name, String path, Consumer<String> output, BoundHostArrays hostArrays) {
        if (name.startsWith(HOST_ARRAYS_PREFIX)) {
            defineHostArrayFixture(vm, name, path, hostArrays);
            return;
        }
        switch (name) {
            case "add" -> vm.defineFunction(path, IntBinaryOperator.class, Integer::sum);
            case "isEven" -> vm.defineFunction(path, IntPredicate.class, value -> value % 2 == 0);
            case "rollDie" ->
                vm.defineFunction(
                        path, IntUnaryOperator.class, sides -> vm.random().rangeI32(1, sides));
            case "fail" -> vm.defineFunction(path, Runnable.class, TestFixtures::fail);
            case "resetSpawn" -> vm.defineFunction(path, Runnable.class, () -> resetSpawn(vm));
            case "check" -> vm.defineFunction(path, Runnable.class, () -> VmInvariants.checkMidCall(vm));
            case "log" ->
                vm.defineFunction(
                        path,
                        handle("log", MethodType.methodType(void.class, Consumer.class, String.class))
                                .bindTo(output));
            default -> {
                var vmType = VM_FIXTURES.get(name);
                if (vmType != null) {
                    vm.defineFunction(path, handle(name, vmType).bindTo(vm));
                    return;
                }
                var type = STATIC_FIXTURES.get(name);
                if (type == null) {
                    throw new IllegalArgumentException("no fixture named '" + name + "'");
                }
                vm.defineFunction(path, handle(name, type));
            }
        }
    }

    /// Defines the fixture `name`, one of `hostArrays.setLength`, `hostArrays.rebind` and `hostArrays.setX`.
    private static void defineHostArrayFixture(Vm vm, String name, String path, BoundHostArrays hostArrays) {
        switch (name) {
            case "hostArrays.setLength" -> vm.defineFunction(path, IntConsumer.class, hostArrays::setLength);
            case "hostArrays.rebind" -> vm.defineFunction(path, Runnable.class, hostArrays::rebind);
            case "hostArrays.setX" -> vm.defineFunction(path, setXHandle().bindTo(hostArrays));
            default -> throw new IllegalArgumentException("no fixture named '" + name + "'");
        }
    }

    // The fixtures below are package-private, not private, because only their method handles use them.

    /// `half(f32) -> f32`.
    static float half(float value) {
        return value / 2;
    }

    /// `advance(f32)`: advances `vm` by the seconds, as a host does between frames ([Vm#advance(float)]).
    static void advance(Vm vm, float seconds) {
        vm.advance(seconds);
    }

    /// `callTwice(Callback)`: runs the callback twice.
    static void callTwice(CallbackFixtures.Callback callback) {
        callback.run();
        callback.run();
    }

    /// `greet(string) -> string`.
    static String greet(String name) {
        return "Hello, " + name + "!";
    }

    /// `requireMonster(string)`: accepts `skeleton`, and fails for any other name as a host function reports a
    /// problem of the script, with a message for its author.
    static void requireMonster(String name) {
        if (!"skeleton".equals(name)) {
            throw new HostFunctionException("no monster named '" + name + "'");
        }
    }

    /// `sumAll(Array<i32>) -> i32`: the sum of a copy of the script's array.
    static int sumAll(int[] values) {
        var sum = 0;
        for (var value : values) {
            sum += value;
        }
        return sum;
    }

    /// `joinAll(Array<string>) -> string`: the strings of a copy of the script's array, separated by `,`.
    static String joinAll(String[] values) {
        return String.join(",", values);
    }

    /// `log(string)`: prints `log: ` and its argument.
    static void log(Consumer<String> output, String message) {
        output.accept("log: " + message);
    }

    /// `nullString() -> string`: returns `null`, which the VM turns into a trap.
    static @Nullable String nullString() {
        return null;
    }

    /// `newCounter(i32) -> Counter`: a new counter starting at `start`.
    static Counter newCounter(int start) {
        return new Counter(start);
    }

    /// `counterValue(Counter) -> i32`: the counter's value.
    static int counterValue(Counter counter) {
        return counter.get();
    }

    /// `incremented(Counter) -> Counter`: adds one to the counter and returns the same counter.
    static Counter incremented(Counter counter) {
        counter.increment();
        return counter;
    }

    /// `describe(Entity) -> string`: the simple name of the entity's class, a space and its name, such as
    /// `Hero Aria`, so a script can see which object Java received.
    static String describe(Entity entity) {
        return entity.getClass().getSimpleName() + " " + entity.name();
    }

    /// `nameOf(Named) -> string`: the name.
    static String nameOf(Named named) {
        return named.name();
    }

    /// `nullHero() -> Hero`: returns `null`, which the VM turns into a trap.
    static @Nullable Hero nullHero() {
        return null;
    }

    /// `probeReceive(Probe, string)`: gives the text to the probe.
    static void probeReceive(Probe probe, String text) {
        probe.receive(text);
    }

    /// `probeReceived(Probe) -> string`: what the probe received.
    static String probeReceived(Probe probe) {
        return probe.received();
    }

    /// `spawnPoint() -> vec3`: the record `Position(1, 2, 3)`, which the script reads as a `vec3`.
    static Position spawnPoint() {
        return new Position(1, 2, 3);
    }

    /// `offset(vec3, f32) -> vec3`: the position with `delta` added to each coordinate, a record built from the
    /// script's `vec3` and a new record returned.
    static Position offset(Position position, float delta) {
        return new Position(position.x() + delta, position.y() + delta, position.z() + delta);
    }

    /// `nullPosition() -> vec3`: returns `null`, which the VM turns into a trap.
    static @Nullable Position nullPosition() {
        return null;
    }

    /// `statsOf(i32) -> Stats`: the record `Stats(n, n * 2)`, which the script reads as the engine struct `Stats`.
    static Stats statsOf(int n) {
        return new Stats(n, n * 2);
    }

    /// `resetSpawn()`: sets the global variable `world.spawn` to `Position(0, 0, 0)` through its handle, while a
    /// script runs (milestone 4 design 8.3).
    static void resetSpawn(Vm vm) {
        vm.variable("world.spawn").set(new Position(0, 0, 0));
    }

    /// `spawnText() -> string`: the text form of the record the global variable `world.spawn` holds, read through
    /// its handle while a script runs, as `Record.toString` gives it: `Position[x=1.0, y=2.0, z=3.0]`.
    static String spawnText(Vm vm) {
        return String.valueOf(vm.variable("world.spawn").get());
    }

    /// `callingBack() -> Failing`: a [Failing] whose `callBack(module, function)` calls that function of `vm`.
    static Failing callingBack(Vm vm) {
        return new Failing((module, function) -> vm.call(module, function));
    }

    /// `fail()`: throws an exception, which the VM turns into a trap.
    private static void fail() {
        throw new IllegalStateException("the fixture 'fail' failed");
    }

    /// Returns the method handle of [BoundHostArrays#setX(int, float)], which no JDK functional interface fits.
    private static MethodHandle setXHandle() {
        try {
            return MethodHandles.lookup()
                    .findVirtual(
                            BoundHostArrays.class, "setX", MethodType.methodType(void.class, int.class, float.class));
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("missing fixture method setX", exception);
        }
    }

    private static MethodHandle handle(String name, MethodType type) {
        try {
            return MethodHandles.lookup().findStatic(TestFixtures.class, name, type);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("missing fixture method " + name, exception);
        }
    }
}
