package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.internal.runtime.VmInvariants;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/// Host arrays (milestone 5 design 6): declared on the engine, bound per VM to the host's primitive arrays, and read
/// and written in place by scripts. Public, so that the records nested in it can be declared.
public class HostArrayTest {

    private final List<String> printed = new ArrayList<>();

    /// Creates the test; public, as the class is.
    public HostArrayTest() {}

    // The checks of a declaration (design 6.1).

    @Test
    void theColumnsOfAScalarElementTypeAreOneValueColumn() {
        var engine = Engine.builder()
                .declareHostArray("counts", ScriptType.I32)
                .declareHostArray("speeds", ScriptType.F32)
                .declareHostArray("flags", ScriptType.BOOL)
                .build();
        var vm = engine.newVm(printed::add);

        assertThat(vm.hostArray("counts").columns()).containsExactly(new HostColumn("value", int[].class));
        assertThat(vm.hostArray("speeds").columns()).containsExactly(new HostColumn("value", float[].class));
        assertThat(vm.hostArray("flags").columns()).containsExactly(new HostColumn("value", boolean[].class));
        assertThat(vm.hostArray("counts").elementType()).isEqualTo(ScriptType.I32);
        assertThat(vm.hostArray("counts").name()).isEqualTo("counts");
        assertThat(vm.hostArray("counts").length()).isZero();
    }

    /// Nested records are flattened in component order, each scalar a column named by its path.
    @Test
    void theColumnsOfARecordAreItsScalarPathsInOrder() {
        var vm = particleVm();
        var particles = vm.hostArray("particles");

        assertThat(particles.columns())
                .containsExactly(
                        new HostColumn("position.x", float[].class),
                        new HostColumn("position.y", float[].class),
                        new HostColumn("velocity.x", float[].class),
                        new HostColumn("velocity.y", float[].class),
                        new HostColumn("alive", boolean[].class),
                        new HostColumn("cell.count", int[].class),
                        new HostColumn("cell.lit", boolean[].class));
        assertThat(particles.elementType()).isEqualTo(ScriptType.of(Particle.class));
        assertThat(vm.hostArray("particles")).isSameAs(particles);
    }

    @Test
    void aComponentThatIsNoColumnIsRefusedWhenTheEngineIsBuilt() {
        assertRefusedComponent(Labelled.class, "its component 'label' is of type 'string'");
        assertRefusedComponent(Owned.class, "its component 'owner' is of type 'Owner'");
        assertRefusedComponent(MaybeMoving.class, "its component 'velocity' is of type 'Option<Vector>'");
        assertRefusedComponent(
                Hollow.class, "its component 'nothing' is the struct 'Nothing', whose record has no " + "components");
        assertRefusedComponent(Nothing.class, "its element is the struct 'Nothing', whose record has no components");
    }

    private static void assertRefusedComponent(Class<? extends Record> record, String reason) {
        var builder = Engine.builder()
                .declareClass(Owner.class)
                .declareStruct(Vector.class)
                .declareStruct(Nothing.class);
        if (record != Nothing.class) {
            builder.declareStruct(record);
        }
        builder.declareHostArray("things", ScriptType.of(record));

        assertThatThrownBy(builder::build)
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("host array 'things' cannot hold its element type: " + reason + "; ");
    }

    @Test
    void anElementTypeThatIsNoScalarNorStructRecordIsRefusedAtOnce() {
        var builder = Engine.builder().declareClass(Owner.class).declareStruct(Vector.class);

        for (var type : List.of(
                ScriptType.STRING,
                ScriptType.STRING.nullable(),
                ScriptType.VOID,
                ScriptType.of(Owner.class),
                ScriptType.of(Vector.class).nullable(),
                ScriptType.of(Cell.class))) {
            assertThatThrownBy(() -> builder.declareHostArray("things", type))
                    .as(type.name())
                    .isExactlyInstanceOf(IllegalArgumentException.class)
                    .hasMessageStartingWith("host array 'things' cannot have elements of type '" + type.name() + "'");
        }
    }

    @Test
    @SuppressWarnings("NullAway")
    void theNameFollowsTheRulesOfEngineDefinitions() {
        var builder = Engine.builder().defineConstant("limit", ScriptType.I32, 3);

        assertThatThrownBy(() -> builder.declareHostArray(null, ScriptType.I32))
                .isExactlyInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> builder.declareHostArray("a", null)).isExactlyInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> builder.declareHostArray("not valid", ScriptType.I32))
                .isExactlyInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> builder.declareHostArray("limit", ScriptType.I32))
                .isExactlyInstanceOf(IllegalStateException.class);
        builder.declareHostArray("world.particles", ScriptType.F32);
        assertThatThrownBy(() -> builder.declareHostArray("world.particles", ScriptType.I32))
                .isExactlyInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> builder.defineConstant("world", ScriptType.I32, 1))
                .isExactlyInstanceOf(IllegalStateException.class);
    }

    /// A VM cannot define the path again, `variable` refuses it, and `hostArray` refuses any other path.
    @Test
    @SuppressWarnings("NullAway")
    void aVmCannotDefineTheNameAgainNorReadItAsAVariable() {
        var vm = scalarVm();

        assertThatThrownBy(() -> vm.defineVariable("speeds", ScriptType.F32, 1.0f))
                .isExactlyInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> vm.defineConstant("speeds", ScriptType.F32, 1.0f))
                .isExactlyInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> vm.variable("speeds"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("'speeds' is not a global variable: it is a host array");
        assertThatThrownBy(() -> vm.hostArray("other"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("the engine declares no host array 'other'");
        assertThatThrownBy(() -> vm.hostArray(null)).isExactlyInstanceOf(NullPointerException.class);
    }

    // The checks of a binding (design 6.2).

    @Test
    @SuppressWarnings("NullAway")
    void bindChecksEachColumnBeforeItChangesAnything() {
        var vm = particleVm();
        var particles = vm.hostArray("particles");
        var floats = new float[2];
        particles.bind(
                1, new float[1], new float[1], new float[1], new float[1], new boolean[1], new int[1], new boolean[1]);

        assertBindRefused(
                particles,
                "host array 'particles' has 7 columns [position.x, position.y, velocity.x, "
                        + "velocity.y, alive, cell.count, cell.lit], but 1 arrays were given",
                0,
                new float[0]);
        assertBindRefused(
                particles,
                "column 'velocity.x' of host array 'particles': its array is null",
                0,
                new float[0],
                new float[0],
                null,
                new float[0],
                new boolean[0],
                new int[0],
                new boolean[0]);
        assertBindRefused(
                particles,
                "column 'alive' of host array 'particles': its array must be a boolean[], not " + "a int[]",
                0,
                new float[0],
                new float[0],
                new float[0],
                new float[0],
                new int[0],
                new int[0],
                new boolean[0]);
        assertBindRefused(
                particles,
                "column 'position.y' of host array 'particles': its array is also given for " + "column 'position.x'",
                0,
                floats,
                floats,
                new float[0],
                new float[0],
                new boolean[0],
                new int[0],
                new boolean[0]);
        assertBindRefused(
                particles,
                "the length of host array 'particles' cannot be negative: -1",
                -1,
                new float[0],
                new float[0],
                new float[0],
                new float[0],
                new boolean[0],
                new int[0],
                new boolean[0]);
        assertBindRefused(
                particles,
                "column 'cell.count' of host array 'particles': its array has 1 entries, " + "fewer than the length 2",
                2,
                new float[2],
                new float[2],
                new float[2],
                new float[2],
                new boolean[2],
                new int[1],
                new boolean[2]);
        assertThatThrownBy(() -> particles.bind(0, (Object[]) null)).isExactlyInstanceOf(NullPointerException.class);
        assertThat(particles.length()).isEqualTo(1);
    }

    private static void assertBindRefused(HostArray hostArray, String message, int length, Object... columns) {
        assertThatThrownBy(() -> hostArray.bind(length, columns))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage(message);
    }

    /// Two columns sharing one array would make two fields one: an array bound to another host array of the VM is
    /// refused, and accepted again once that one binds others.
    @Test
    void anArrayBoundToAnotherHostArrayOfTheVmIsRefused() {
        var vm = scalarVm();
        var shared = new float[3];
        vm.hostArray("speeds").bind(3, shared);

        assertThatThrownBy(() -> vm.hostArray("weights").bind(3, shared))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("column 'value' of host array 'weights': its array is bound to the host array 'speeds'");
        vm.hostArray("speeds").bind(3, shared);
        vm.hostArray("speeds").bind(0, new float[0]);
        vm.hostArray("weights").bind(3, shared);
        assertThat(vm.hostArray("weights").length()).isEqualTo(3);
    }

    @Test
    void setLengthChecksTheBoundArrays() {
        var vm = scalarVm();
        var speeds = vm.hostArray("speeds");
        speeds.bind(1, new float[4]);

        speeds.setLength(4);
        assertThat(speeds.length()).isEqualTo(4);
        assertThatThrownBy(() -> speeds.setLength(5))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("column 'value' of host array 'speeds': its array has 4 entries, fewer than the length 5");
        assertThatThrownBy(() -> speeds.setLength(-1)).isExactlyInstanceOf(IllegalArgumentException.class);
        assertThat(speeds.length()).isEqualTo(4);
    }

    // What scripts see.

    /// Scripts read and write the host's arrays in place, against the length the host set; the host sees their
    /// writes, and they see the host's between calls.
    @Test
    void scriptsReadAndWriteTheHostsArraysInPlace() {
        var vm = scalarVm();
        var speeds = new float[] {1.0f, 2.0f, 3.0f, 4.0f};
        vm.hostArray("speeds").bind(3, speeds);
        vm.load(Source.of("game.script", """
                export fn total() -> f32 {
                    var sum = 0.0;
                    for s in speeds { sum += s; }
                    return sum;
                }
                export fn slow() { for var s in speeds { s = s / 2.0; } }
                export fn count() -> i32 { return speeds.length; }
                """));

        assertThat(vm.call("game", "total")).isEqualTo(6.0f);
        vm.call("game", "slow");
        assertThat(speeds).containsExactly(0.5f, 1.0f, 1.5f, 4.0f);
        speeds[0] = 10.0f;
        vm.hostArray("speeds").setLength(4);
        assertThat(vm.call("game", "total")).isEqualTo(16.5f);
        assertThat(vm.call("game", "count")).isEqualTo(4);
        VmInvariants.check(vm);
    }

    /// A host function writing the host's arrays while a script loop iterates them: the loop, which hoisted the
    /// columns, sees each entry as the host left it, and so does a parameter that the host array was lent to.
    @Test
    void hostWritesAreSeenInALoopAndByALentParameter() {
        var vm = scalarVm();
        var speeds = new float[] {1.0f, 2.0f, 3.0f};
        vm.hostArray("speeds").bind(3, speeds);
        vm.defineFunction("bump", IntConsumer.class, index -> speeds[index] += 10.0f);
        vm.load(Source.of("game.script", """
                fn sum(values: Array<f32>) -> f32 {
                    bump(2);
                    var total = 0.0;
                    for v in values { total += v; }
                    return total;
                }
                export fn inLoop() -> f32 {
                    var total = 0.0;
                    for i, s in speeds { bump(2); total += s; }
                    return total;
                }
                export fn inCall() -> f32 { return sum(speeds); }
                """));

        // The loop reads each element before its body bumps it: the third reads 23 after two bumps.
        assertThat(vm.call("game", "inLoop")).isEqualTo(1.0f + 2.0f + 23.0f);
        assertThat(vm.call("game", "inCall")).isEqualTo(1.0f + 2.0f + 43.0f);
        VmInvariants.check(vm);
    }

    /// `bind` and `setLength` throw while a loop pins the host array or a loan holds it, which reaches the script as
    /// a `java exception` trap; outside them, from the same host function, they work.
    @Test
    void bindAndSetLengthThrowDuringALoopOrALoan() {
        var vm = scalarVm();
        var speeds = vm.hostArray("speeds");
        speeds.bind(2, new float[2]);
        var failures = new ArrayList<String>();
        Consumer<Runnable> recording = action -> {
            try {
                action.run();
            } catch (IllegalStateException refused) {
                failures.add(refused.getMessage());
            }
        };
        vm.defineFunction("rebind", Runnable.class, () -> recording.accept(() -> speeds.bind(2, new float[2])));
        vm.defineFunction("resize", Runnable.class, () -> recording.accept(() -> speeds.setLength(1)));
        vm.load(Source.of("game.script", """
                fn lent(values: Array<f32>) { rebind(); resize(); }
                export fn inForVar() { for var s in speeds { rebind(); resize(); } }
                export fn inSnapshotLoop() { for s in speeds { rebind(); resize(); } }
                export fn inCall() { lent(speeds); }
                export fn outside() { rebind(); resize(); }
                """));

        vm.call("game", "inForVar");
        assertThat(failures)
                .containsExactly(
                        "host array 'speeds' cannot be bound or resized while a script loop iterates it",
                        "host array 'speeds' cannot be bound or resized while a script loop iterates it",
                        "host array 'speeds' cannot be bound or resized while a script loop iterates it",
                        "host array 'speeds' cannot be bound or resized while a script loop iterates it");
        failures.clear();
        vm.call("game", "inSnapshotLoop");
        vm.call("game", "inCall");
        assertThat(failures)
                .hasSize(6)
                .allMatch(message -> message.equals(
                        "host array 'speeds' cannot be bound or resized while a script has borrowed it"));
        failures.clear();
        vm.call("game", "outside");
        assertThat(failures).isEmpty();
        assertThat(speeds.length()).isEqualTo(1);
        VmInvariants.check(vm);
    }

    /// Unhandled, the refusal reaches the script as a `java exception` trap, which leaves the host array as it was.
    @Test
    void anUnhandledRefusalIsAJavaExceptionTrap() {
        var vm = scalarVm();
        var speeds = vm.hostArray("speeds");
        speeds.bind(2, new float[2]);
        vm.defineFunction("resize", Runnable.class, () -> speeds.setLength(0));
        vm.load(Source.of("game.script", "export fn run() { for var s in speeds { resize(); } }"));

        assertThatThrownBy(() -> vm.call("game", "run"))
                .isInstanceOfSatisfying(
                        ScriptTrap.class, trap -> assertThat(trap.kind()).isEqualTo(TrapKind.JAVA_EXCEPTION));
        assertThat(speeds.length()).isEqualTo(2);
        speeds.setLength(0);
        VmInvariants.check(vm);
    }

    /// Two VMs of one engine bind arrays of their own to the same host array.
    @Test
    void twoVmsOfOneEngineBindDifferentArrays() {
        var engine = scalarEngine();
        var first = engine.newVm(printed::add);
        var second = engine.newVm(printed::add);
        first.hostArray("speeds").bind(2, new float[] {1.0f, 2.0f});
        second.hostArray("speeds").bind(1, new float[] {5.0f});
        var source = Source.of("game.script", "export fn first() -> f32 { return speeds[0]; }");

        first.load(source);
        second.install(engine.compile(source, second.definitions()));

        assertThat(first.call("game", "first")).isEqualTo(1.0f);
        assertThat(second.call("game", "first")).isEqualTo(5.0f);
        assertThat(first.hostArray("speeds")).isNotSameAs(second.hostArray("speeds"));
    }

    /// A snippet compiled on another thread against a snapshot reads and writes the host array of the VM it runs
    /// in.
    @Test
    void theSnapshotCompilePathLinksTheVmsHostArray() throws InterruptedException {
        var engine = scalarEngine();
        var vm = engine.newVm(printed::add);
        var speeds = new float[] {1.0f, 2.0f};
        vm.hostArray("speeds").bind(2, speeds);
        var definitions = vm.definitions();
        var compiled = new CompiledSnippet[1];
        var thread = Thread.ofPlatform()
                .start(() -> compiled[0] =
                        engine.compileSnippet("speeds[1] += 1.0; speeds[1]", ScriptType.F32, definitions));
        thread.join();

        var snippet = vm.snippet(compiled[0], FloatSupplier.class);

        assertThat(snippet.get()).isEqualTo(3.0f);
        assertThat(speeds[1]).isEqualTo(3.0f);
    }

    /// A struct element type: scripts read and write fields of elements in place, and a copy is independent of
    /// the host's later writes.
    @Test
    void structElementsAreReadAndWrittenThroughTheirColumns() {
        var vm = particleVm();
        var xs = new float[] {1.0f, 2.0f};
        var alive = new boolean[] {true, false};
        var counts = new int[] {3, 4};
        vm.hostArray("particles")
                .bind(2, xs, new float[2], new float[] {0.5f, 0.5f}, new float[2], alive, counts, new boolean[2]);
        vm.load(Source.of("game.script", """
                var snapshot: Array<Particle> = [];
                export fn step() {
                    for var p in particles {
                        if p.alive { p.position.x += p.velocity.x; p.cell.count += 1; }
                    }
                    snapshot = particles;
                }
                export fn snapshotX() -> f32 { return snapshot[0].position.x; }
                """));

        vm.call("game", "step");
        xs[0] = 100.0f;

        assertThat(xs).containsExactly(100.0f, 2.0f);
        assertThat(counts).containsExactly(4, 4);
        assertThat(vm.call("game", "snapshotX")).isEqualTo(1.5f);
        VmInvariants.check(vm);
    }

    private Vm scalarVm() {
        return scalarEngine().newVm(printed::add);
    }

    private static Engine scalarEngine() {
        return Engine.builder()
                .declareHostArray("speeds", ScriptType.F32)
                .declareHostArray("weights", ScriptType.F32)
                .build();
    }

    private Vm particleVm() {
        return Engine.builder()
                .declareStruct(Vector.class)
                .declareStruct(Cell.class)
                .declareStruct(Particle.class)
                .declareHostArray("particles", ScriptType.of(Particle.class))
                .build()
                .newVm(printed::add);
    }

    /// A snippet that returns an `f32`.
    @FunctionalInterface
    public interface FloatSupplier {

        /// Runs the snippet.
        float get();
    }

    /// A 2D vector.
    public record Vector(float x, float y) {}

    /// A record with an `int` and a `boolean`.
    public record Cell(int count, boolean lit) {}

    /// The element type of the host array `particles`.
    public record Particle(Vector position, Vector velocity, boolean alive, Cell cell) {}

    /// A record with a string component.
    public record Labelled(String label, int value) {}

    /// A record with a component of a declared class.
    public record Owned(Owner owner) {}

    /// A record with a nullable record component.
    @NullMarked
    public record MaybeMoving(Vector position, @Nullable Vector velocity) {}

    /// A record without components.
    public record Nothing() {}

    /// A record with a component without components.
    public record Hollow(Nothing nothing, int value) {}

    /// A declared class.
    public static final class Owner {

        /// Creates an owner.
        public Owner() {}
    }
}
