package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.internal.runtime.VmInvariants;
import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.EnumSource;

/// Design 10 through `vm.restore`: the four phases, positions and dispatch order, the installation counter, the
/// refusals of SP1 and SP3, a save restored into two VMs at once, and a failed restore that leaves the VM unusable.
@ParameterizedClass
@EnumSource(Metering.class)
class RestoreTest {

    private static final String UNUSABLE = "this VM's restore failed; create a new VM";

    private static final String LOCKED = "the VM cannot be used while it is saved, restored or reloaded";

    private static final String DEFINITIONS_LOCKED =
            "the VM's modules and definitions cannot change during a restore or reload";

    private final Metering metering;
    private final Engine engine;

    private final List<String> printed = new ArrayList<>();

    RestoreTest(Metering metering) {
        this.metering = metering;
        engine = builder().build();
    }

    private Engine.Builder builder() {
        return metering.builder()
                .declareClass(SaveFixtures.Item.class)
                .declareClass(CallbackFixtures.IntCheck.class)
                .declareClass(SaveFixtures.CheckBox.class)
                .declareCodec("item", SaveFixtures.Item.class, new SaveFixtures.ItemCodec())
                .defineFunction("item", SaveFixtures.ItemSource.class, SaveFixtures.Item::new)
                .declareEvent("tick", ScriptType.I32);
    }

    private static Source source(String name, String text) {
        return Source.of(name + ".script", text);
    }

    private static byte[] saveOf(Engine engine, Source... sources) {
        var vm = engine.newVm(_ -> {});
        vm.loadAll(List.of(sources));
        return vm.save();
    }

    private Vm restored(Engine engine, byte[] bytes, Source... sources) {
        return restored(engine, bytes, _ -> {}, sources);
    }

    private Vm restored(Engine engine, byte[] bytes, Consumer<Vm> host, Source... sources) {
        var vm = engine.newVm(printed::add);
        host.accept(vm);
        vm.restore(SavedVm.parse(bytes), engine.compileAll(List.of(sources), vm.definitions()));
        VmInvariants.check(vm);
        return vm;
    }

    @Test
    void onlyTheInitialisersOfNewVariablesRunInDeclarationOrder() {
        var bytes = saveOf(engine, source("m", """
                var kept = 5;
                print("old statement");
                export fn show() -> string { return "${kept}"; }
                """));
        var vm = restored(engine, bytes, source("m", """
                fn noted(text: string, value: i32) -> i32 { print(text); return value; }
                var first = noted("first", 1);
                var kept = noted("kept", 6);
                var second = noted("second", first + 1);
                print("new statement");
                export fn show() -> string { return "${first} ${kept} ${second}"; }
                """));
        assertThat(printed).containsExactly("first", "second");
        assertThat(vm.call("m", "show")).isEqualTo("1 5 2");
    }

    @Test
    void aNewModuleRunsItsWholeInitialiser() {
        var bytes = saveOf(engine, source("m", "export var n = 3;"));
        var vm = restored(engine, bytes, source("m", "export var n = 4;"), source("extra", """
                import m;
                var copy = m.n;
                print("extra sees ${copy}");
                export fn show() -> i32 { return copy; }
                """));
        assertThat(printed).containsExactly("extra sees 3");
        assertThat(vm.call("extra", "show")).isEqualTo(3);
    }

    /// S9: a module's handlers join the registry only once its own new variables are initialised, so an event an
    /// earlier module's initialiser raises does not reach a later module's handler.
    @Test
    void aLaterModulesHandlerDoesNotRunDuringAnEarlierModulesInitialiser() {
        var bytes = saveOf(
                engine,
                source("p", "var a = 1;"),
                source("q", "var b = 2;\non tick(n: i32) { print(\"q old ${n}\"); }"));
        var vm = restored(
                engine,
                bytes,
                source("p", "var a = 1;\nvar raised = raise();\nfn raise() -> i32 { events.tick.raise(7); return 0; }"),
                source("q", """
                        var b = 2;
                        var fresh = "fresh";
                        on tick(n: i32) { print("q ${fresh} ${n}"); }
                        """));
        assertThat(printed).isEmpty();
        vm.raise("tick", 8);
        assertThat(printed).containsExactly("q fresh 8");
    }

    /// S1 (plan amendment 137): a restore lists a module's restored subscriptions after its own initialisers, so
    /// that an event a new initialiser raises reaches only the subscriptions that initialiser made, and an
    /// earlier module's; a reload, whose subscriptions never left their registries, differs
    /// (`HotReloadTest.aRaiseInANewInitialiserReachesEveryKeptSubscription`).
    @Test
    void aRaiseInANewInitialiserReachesOnlyTheSubscriptionsListedSoFar() {
        var other = source(
                "o",
                "let os = events.tick.subscribe(fn(n: i32) => print(\"o\"));\non tick(n: i32) { print(\"o.on\"); }");
        var bytes = saveOf(
                engine,
                source("m", "let s1 = events.tick.subscribe(fn(n: i32) => print(\"m.s1\"));\non tick(n: i32) {}"),
                other);
        var vm = restored(engine, bytes, source("m", """
                        let s1 = events.tick.subscribe(fn(n: i32) => print("m.s1"));
                        let s2 = events.tick.subscribe(fn(n: i32) => print("m.s2"));
                        on tick(n: i32) { print("m.on v2"); }
                        var raised = raise();
                        fn raise() -> i32 { events.tick.raise(1); return 1; }
                        """), other);

        assertThat(printed).containsExactly("m.s2");
        printed.clear();
        vm.raise("tick", 2);
        assertThat(printed).containsExactly("m.on v2", "m.s1", "m.s2", "o.on", "o");
    }

    @Test
    void positionsAndDispatchOrderFollowTheSavedModules() {
        var engine = this.engine;
        var original = engine.newVm(_ -> {});
        original.load(source("late", "on tick(n: i32) { print(\"late ${n}\"); }"));
        original.load(source("early", """
                on tick(n: i32) { print("early ${n}"); }
                var s = events.tick.subscribe(fn(n: i32) => print("early sub ${n}"));
                """));
        var bytes = original.save();
        // The list order differs from the saved order: the saved order decides dispatch.
        var vm = restored(
                engine,
                bytes,
                source("early", """
                        on tick(n: i32) { print("early ${n}"); }
                        var s = events.tick.subscribe(fn(n: i32) => print("early sub ${n}"));
                        """),
                source("late", "on tick(n: i32) { print(\"late ${n}\"); }"),
                source("added", "on tick(n: i32) { print(\"added ${n}\"); }"));
        vm.raise("tick", 1);
        assertThat(printed).containsExactly("late 1", "early 1", "early sub 1", "added 1");
        printed.clear();
        // R2-m2: a later load takes the number after the highest position.
        vm.load(source("later", "on tick(n: i32) { print(\"later ${n}\"); }"));
        vm.raise("tick", 2);
        assertThat(printed).containsExactly("late 2", "early 2", "early sub 2", "added 2", "later 2");
        VmInvariants.check(vm);
        var again = restored(
                engine,
                vm.save(),
                source("early", """
                        on tick(n: i32) { print("early ${n}"); }
                        var s = events.tick.subscribe(fn(n: i32) => print("early sub ${n}"));
                        """),
                source("late", "on tick(n: i32) { print(\"late ${n}\"); }"),
                source("added", "on tick(n: i32) { print(\"added ${n}\"); }"),
                source("later", "on tick(n: i32) { print(\"later ${n}\"); }"));
        printed.clear();
        again.raise("tick", 3);
        assertThat(printed).containsExactly("late 3", "early 3", "early sub 3", "added 3", "later 3");
    }

    /// D3: a subscription made after the restore comes after the restored ones of its module and event.
    @Test
    void aNewSubscriptionComesAfterTheRestoredOnes() {
        var text = """
                var first = events.tick.subscribe(fn(n: i32) => print("first ${n}"));
                var second = events.tick.subscribe(fn(n: i32) => print("second ${n}"));
                var third = first;
                export fn more() { third = events.tick.subscribe(fn(n: i32) => print("third ${n}")); }
                """;
        var vm = restored(engine, saveOf(engine, source("m", text)), source("m", text));
        vm.call("m", "more");
        vm.raise("tick", 1);
        assertThat(printed).containsExactly("first 1", "second 1", "third 1");
        VmInvariants.check(vm);
    }

    @Test
    void aVmInWhichAModuleWasEverInstalledIsRefused() {
        var bytes = saveOf(engine, source("m", "var n = 1;"));
        var vm = engine.newVm(_ -> {});
        vm.load(source("other", "var x = 1;"));
        var modules = engine.compileAll(List.of(source("m", "var n = 1;")), vm.definitions());
        assertThatThrownBy(() -> vm.restore(SavedVm.parse(bytes), modules))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("restore needs a VM in which no module was ever installed");
        assertThat(vm.evaluate("1 + 1")).isEqualTo(2);
    }

    @Test
    void aModuleOfAnotherEngineIsRefused() {
        var bytes = saveOf(engine, source("m", "var n = 1;"));
        var other = builder().build();
        var vm = engine.newVm(_ -> {});
        var modules = other.compileAll(
                List.of(source("m", "var n = 1;")), other.newVm(_ -> {}).definitions());
        assertThatThrownBy(() -> vm.restore(SavedVm.parse(bytes), modules))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("module 'm' was compiled by another engine than this VM's");
    }

    /// Phase 1 fails before the VM changes: every difference of the modules at once (R2-m9), or an unresolved
    /// mismatch; the VM stays usable, and a later restore succeeds.
    @Test
    void aFailureOfPhaseOneLeavesTheVmUsable() {
        var bytes = saveOf(engine, source("m", "var n = 1;"));
        var vm = engine.newVm(printed::add);
        vm.defineVariable("gold", ScriptType.I32, 1);
        var compiling = engine.newVm(_ -> {});
        compiling.defineVariable("gold", ScriptType.STRING, "");
        compiling.defineVariable("silver", ScriptType.I32, 2);
        var stale = compiling.loadAll(List.of(
                source("m", "var n = 1;\nexport fn f() -> string { return gold; }"),
                source("o", "export fn g() -> i32 { return silver; }")));
        assertThatThrownBy(() -> vm.restore(SavedVm.parse(bytes), stale))
                .isInstanceOf(DefinitionsChangedException.class)
                .satisfies(exception -> assertThat(
                                String.valueOf(exception.getMessage()).lines())
                        .hasSize(2));
        var renamed = engine.compileAll(List.of(source("m", "var count = 1;")), vm.definitions());
        assertThatThrownBy(() -> vm.restore(SavedVm.parse(bytes), renamed)).isInstanceOf(StateMismatchException.class);
        assertThat(vm.evaluate("gold + 1")).isEqualTo(2);
        VmInvariants.check(vm);
        vm.restore(SavedVm.parse(bytes), engine.compileAll(List.of(source("m", "var n = 1;")), vm.definitions()));
        VmInvariants.check(vm);
    }

    /// V4: a fieldless struct of the save must be a fieldless struct of this VM's engine; otherwise the save is
    /// invalid, whatever the migration, and the VM stays usable.
    @Test
    void aFieldlessStructTheEngineDoesNotDeclareIsInvalid() {
        var saving = metering.builder().declareStruct(SaveFixtures.Marker.class).build();
        var bytes = saveOf(saving, source("m", "var markers = [Marker {}, Marker {}];"));
        var vm = engine.newVm(_ -> {});
        var modules = engine.compileAll(List.of(source("m", "var markers: List<i32> = [];")), vm.definitions());
        assertThatThrownBy(() -> vm.restore(SavedVm.parse(bytes), modules, _ -> Resolution.drop()))
                .isInstanceOf(InvalidSaveException.class)
                .hasMessageContaining(
                        "the struct 'Marker' has no fields, and the engine declares no struct of that name");
        assertThat(vm.evaluate("1 + 1")).isEqualTo(2);
        var restored = saving.newVm(_ -> {});
        restored.restore(
                SavedVm.parse(bytes),
                saving.compileAll(List.of(source("m", "var markers = [Marker {}];")), restored.definitions()));
        VmInvariants.check(restored);
    }

    /// SP1: a restore from inside a call into the VM is refused, and changes nothing.
    @Test
    void aRestoreDuringACallIsRefused() {
        var bytes = saveOf(engine, source("m", "var n = 1;"));
        var vm = engine.newVm(_ -> {});
        var failure = new ArrayList<String>();
        vm.defineFunction("attempt", Runnable.class, () -> {
            try {
                vm.restore(SavedVm.parse(bytes), List.of());
            } catch (IllegalStateException expected) {
                failure.add(expected.getMessage());
            }
        });
        vm.evaluate("attempt()");
        assertThat(failure).containsExactly("a VM can be restored or reloaded only between calls into it");
    }

    /// SP3: while phase 1 runs a codec, every method of the VM is refused, and the restore goes on.
    @Test
    void aCodecReadingTheSaveCannotUseTheVm() {
        var refusals = new ArrayList<String>();
        var holder = new Vm[1];
        var engine = metering.builder()
                .declareClass(SaveFixtures.Item.class)
                .declareCodec("item", SaveFixtures.Item.class, new ValueCodec<SaveFixtures.Item>() {
                    @Override
                    public void write(SaveFixtures.Item value, DataOutput output) throws IOException {
                        output.writeInt(value.id());
                    }

                    @Override
                    public SaveFixtures.Item read(DataInput input) throws IOException {
                        var vm = holder[0];
                        if (vm != null) {
                            try {
                                vm.evaluate("1");
                            } catch (IllegalStateException expected) {
                                refusals.add(expected.getMessage());
                            }
                        }
                        return new SaveFixtures.Item(input.readInt());
                    }
                })
                .defineFunction("item", SaveFixtures.ItemSource.class, SaveFixtures.Item::new)
                .build();
        var bytes = saveOf(engine, source("m", "var held = item(4);\nexport fn id() -> i32 { return held.id(); }"));
        var vm = engine.newVm(_ -> {});
        holder[0] = vm;
        vm.restore(
                SavedVm.parse(bytes),
                engine.compileAll(
                        List.of(source("m", "var held = item(4);\nexport fn id() -> i32 { return held.id(); }")),
                        vm.definitions()));
        assertThat(refusals).isNotEmpty().allMatch(LOCKED::equals);
        assertThat(vm.call("m", "id")).isEqualTo(4);
    }

    /// SP3: while phase 3 runs an initialiser, the host cannot change the VM's modules or definitions, but scripts
    /// run.
    @Test
    void anInitialiserCannotChangeTheVmsDefinitions() {
        var bytes = saveOf(engine, source("m", "var n = 1;"));
        var refusals = new ArrayList<String>();
        var vm = restored(
                engine,
                bytes,
                host -> host.defineFunction("meddle", Runnable.class, () -> {
                    for (Runnable attempt : List.<Runnable>of(
                            () -> host.defineVariable("x", ScriptType.I32, 1),
                            () -> host.defineConstant("y", ScriptType.I32, 1),
                            () -> host.load(source("z", "var z = 1;")),
                            () -> host.permitReplacement("meddle", "m"))) {
                        try {
                            attempt.run();
                        } catch (IllegalStateException expected) {
                            refusals.add(expected.getMessage());
                        }
                    }
                }),
                source("m", "var n = 1;\nvar fresh = meddleThen();\nfn meddleThen() -> i32 { meddle(); return 2; }"));
        assertThat(refusals).hasSize(4).allMatch(DEFINITIONS_LOCKED::equals);
        assertThat(vm.evaluate("1 + 2")).isEqualTo(3);
        vm.defineVariable("x", ScriptType.I32, 1);
    }

    /// Design 10.1: a module the save lists replaces a function another module of the list publishes, without
    /// the permission the restoring VM cannot give before the publisher is installed; of two modules that replaced
    /// it, the one later in the saved order is in force, whatever the order of the list.
    @Test
    void theReplacementInForceIsRestored() {
        var original = engine.newVm(_ -> {});
        var waves = original.load(source("waves", "export global fn spawnWave(size: i32) -> i32 { return size; }"));
        original.permitReplacement("spawnWave", "first");
        var first =
                original.load(source("first", "export global fn spawnWave(size: i32) -> i32 { return size * 10; }"));
        original.permitReplacement("spawnWave", "second");
        var second =
                original.load(source("second", "export global fn spawnWave(size: i32) -> i32 { return size * 100; }"));
        var bytes = original.save();

        var vm = engine.newVm(_ -> {});
        vm.restore(SavedVm.parse(bytes), List.of(waves, second, first));
        VmInvariants.check(vm);
        assertThat(vm.definingModule("spawnWave")).contains("second");
        assertThat(vm.evaluate("spawnWave(3)")).isEqualTo(300);
        assertThat(vm.save()).isEqualTo(bytes);
    }

    /// Design 10.1: a module new to the save needs the restoring VM's permission to replace a function.
    @Test
    void aModuleNewToTheSaveNeedsPermissionToReplace() {
        var original = engine.newVm(_ -> {});
        var waves = original.load(source("waves", "export global fn spawnWave(size: i32) -> i32 { return size; }"));
        var bytes = original.save();
        original.permitReplacement("spawnWave", "added");
        var added =
                original.load(source("added", "export global fn spawnWave(size: i32) -> i32 { return size * 10; }"));

        var vm = engine.newVm(_ -> {});
        assertThatThrownBy(() -> vm.restore(SavedVm.parse(bytes), List.of(waves, added)))
                .isInstanceOf(DefinitionsChangedException.class)
                .hasMessageContaining("'spawnWave'");
        VmInvariants.check(vm);
        assertThat(vm.save()).isEqualTo(engine.newVm(_ -> {}).save());
    }

    /// Design 13.2: one parsed save restored into two VMs on their own threads.
    @Test
    void oneSaveRestoresIntoTwoVmsOnTheirOwnThreads() throws Exception {
        var text = """
                var items = [item(1), item(2)];
                var total = 0;
                export fn add(n: i32) -> i32 { total += n; return total + items.length; }
                """;
        var original = engine.newVm(_ -> {});
        original.load(source("m", text));
        original.call("m", "add", 10);
        var save = SavedVm.parse(original.save());
        try (var executor = Executors.newFixedThreadPool(2)) {
            Callable<Object> task = () -> {
                var vm = engine.newVm(_ -> {});
                vm.restore(save, engine.compileAll(List.of(source("m", text)), vm.definitions()));
                VmInvariants.check(vm);
                return vm.call("m", "add", 1);
            };
            List<Future<Object>> results = executor.invokeAll(List.of(task, task));
            for (var result : results) {
                assertThat(result.get()).isEqualTo(13);
            }
        }
    }

    /// R2-m1: an initialiser that traps leaves the VM unusable; every handle, those obtained before the restore
    /// included, refuses.
    @Test
    void aTrapInAnInitialiserLeavesTheVmUnusable() {
        var engine = metering.builder()
                .declareClass(CallbackFixtures.IntCheck.class)
                .declareClass(SaveFixtures.CheckBox.class)
                .declareHostArray("speeds", ScriptType.F32)
                .declareEvent("tick", ScriptType.I32)
                .build();
        var bytes = saveOf(engine, source("m", "var n = 1;\nexport fn get() -> i32 { return n; }"));
        var vm = engine.newVm(_ -> {});
        var box = new SaveFixtures.CheckBox();
        vm.defineReadOnlyVariable("box", ScriptType.of(SaveFixtures.CheckBox.class), box);
        var gold = vm.defineVariable("gold", ScriptType.I32, 3);
        var speeds = vm.hostArray("speeds");
        var random = vm.random();
        var raiser = vm.event("tick", TickRaiser.class);
        var snippet = vm.snippet("gold + 1", IntSource.class);
        var modules = engine.compileAll(List.of(source("m", """
                        var n = 1;
                        fn keep() -> i32 { box.put(fn(k) => k > gold); return 0; }
                        var kept = keep();
                        var broken = 1 / (n - 1);
                        export fn get() -> i32 { return n; }
                        """)), vm.definitions());
        assertThatThrownBy(() -> vm.restore(SavedVm.parse(bytes), modules)).isInstanceOf(ScriptTrap.class);
        // The initialiser of `kept` gave the host a proxy before the trap.
        var proxy = box.get();

        List<Runnable> uses = List.of(
                () -> vm.call("m", "get"),
                () -> vm.evaluate("1"),
                vm::save,
                () -> vm.load(source("other", "var x = 1;")),
                () -> vm.defineVariable("silver", ScriptType.I32, 1),
                () -> vm.restore(SavedVm.parse(bytes), List.of()),
                () -> vm.variable("gold"),
                () -> vm.hostArray("speeds"),
                gold::getInt,
                () -> gold.setInt(4),
                () -> speeds.bind(1, (Object) new float[] {1f}),
                () -> speeds.setLength(0),
                () -> random.seed(3),
                () -> raiser.raise(1),
                snippet::get,
                () -> proxy.test(1));
        for (var use : uses) {
            assertThatThrownBy(use::run)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage(UNUSABLE);
        }
    }

    /// A snippet that gives an `i32`.
    @FunctionalInterface
    public interface IntSource {
        /// Returns the value.
        int get();
    }

    /// The raiser of the event `tick`.
    @FunctionalInterface
    public interface TickRaiser {
        /// Raises `tick` with `n`.
        void raise(int n);
    }
}
