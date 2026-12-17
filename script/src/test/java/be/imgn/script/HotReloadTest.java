package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.internal.runtime.VmInvariants;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntSupplier;
import java.util.function.IntUnaryOperator;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.EnumSource;

/// Milestone 7 design 11: `vm.reload` and `installReload` replace and add modules in a live VM. After every
/// successful reload the VM's invariants hold ([VmInvariants#checkAfterReload(Vm, VmInvariants.Slots)], the
/// slots of before the reload included), and its save restores into a new VM with the current code and saves
/// again to the same bytes.
@ParameterizedClass
@EnumSource(Metering.class)
class HotReloadTest {

    private static final float FRAME = 1f / 60;

    private final Engine engine;

    private final List<String> printed = new ArrayList<>();
    private final CallbackFixtures.Keeper keeper = new CallbackFixtures.Keeper();
    private final Vm vm;

    /// The current source of each module, by name, in position order.
    private final Map<String, String> current = new LinkedHashMap<>();

    HotReloadTest(Metering metering) {
        engine = metering.builder()
                .declareEvent("hit", ScriptType.I32)
                .declareClass(CallbackFixtures.Callback.class)
                .declareClass(CallbackFixtures.IntCheck.class)
                .declareClass(CallbackFixtures.Keeper.class)
                .mapRecord(CallbackFixtures.Spot.class, "vec3")
                .build();
        vm = newVm(printed);
    }

    private Vm newVm(List<String> output) {
        var newVm = engine.newVm(output::add);
        newVm.defineReadOnlyVariable("host.keeper", ScriptType.of(CallbackFixtures.Keeper.class), keeper);
        newVm.defineVariable("gold", ScriptType.I32, 1);
        newVm.defineVariable("player.name", ScriptType.STRING, "host");
        newVm.defineVariable("spot", ScriptType.of(CallbackFixtures.Spot.class), new CallbackFixtures.Spot(0, 0, 0));
        return newVm;
    }

    private static List<Source> sourcesOf(String... sources) {
        var list = new ArrayList<Source>();
        for (var source : sources) {
            var colon = source.indexOf(':');
            list.add(Source.of(source.substring(0, colon).strip() + ".script", source.substring(colon + 1)));
        }
        return list;
    }

    private void load(String... sources) {
        vm.loadAll(sourcesOf(sources));
        remember(sources);
    }

    private void remember(String... sources) {
        for (var source : sources) {
            var colon = source.indexOf(':');
            current.put(source.substring(0, colon).strip(), source);
        }
    }

    /// Reloads `sources` with `migration`, then checks the VM: its invariants, and its save restored into a new
    /// VM with the current code, saved again to the same bytes.
    private List<Mismatch> reload(Migration migration, String... sources) {
        var slots = VmInvariants.slotsOf(vm);
        var report = vm.reload(sourcesOf(sources), migration);
        remember(sources);
        VmInvariants.checkAfterReload(vm, slots);
        checkReloaded();
        return report;
    }

    private List<Mismatch> reload(String... sources) {
        return reload(Migration.DEFAULT, sources);
    }

    private void checkReloaded() {
        VmInvariants.checkAfterReload(vm);
        var bytes = vm.save();
        var restored = newVm(new ArrayList<>());
        restored.restore(
                SavedVm.parse(bytes),
                engine.compileAll(sourcesOf(current.values().toArray(String[]::new)), restored.definitions()));
        VmInvariants.check(restored);
        assertThat(restored.save()).as("the save of the reloaded VM, restored").isEqualTo(bytes);
    }

    private static void assertUnavailableValue(Supplier<?> call) {
        assertUnavailable(() -> assertThat(call.get()).isNull());
    }

    private static void assertUnavailable(Runnable call) {
        assertThatThrownBy(call::run)
                .isInstanceOfSatisfying(
                        ScriptTrap.class, trap -> assertThat(trap.getMessage()).contains("unavailable"));
    }

    @Test
    void aReloadKeepsTheStateAndRunsTheNewCode() {
        load("""
                m: var count = 0;
                var names = ["a"];
                export fn bump() -> i32 { count += 1; names.add("b"); return count; }
                """);
        vm.call("m", "bump");
        var report = reload("""
                m: var count = 0;
                var names = ["a"];
                var added = names.length * 100;
                export fn bump() -> i32 { count += 10; return count + added; }
                """);

        assertThat(report).isEmpty();
        assertThat(vm.call("m", "bump")).isEqualTo(211);
        checkReloaded();
    }

    @Test
    void aStructWhoseLayoutChangedIsConvertedAsARestoreConvertsIt() {
        load("""
                m: struct Pair { a: i32 }
                var pairs = [Pair { a: 1 }, Pair { a: 2 }];
                export fn sum() -> i32 { var s = 0; for p in pairs { s += p.a; } return s; }
                """);
        reload("""
                m: struct Pair { b: i32 = 10, a: i32 }
                var pairs = [Pair { a: 1 }];
                export fn sum() -> i32 { var s = 0; for p in pairs { s += p.a + p.b; } return s; }
                """);

        assertThat(vm.call("m", "sum")).isEqualTo(23);
    }

    @Test
    void anImporterOutsideTheBatchFollowsAReplacementWhoseInterfaceIsUnchanged() {
        load(
                "lib: export var base = 1;\nexport fn f() -> i32 { base += 1; return base; }",
                "app: import lib;\nexport fn g() -> i32 { return lib.f() * 10 + lib.base; }");
        assertThat(vm.call("app", "g")).isEqualTo(22);
        reload("lib: export var base = 1;\nexport fn f() -> i32 { base += 100; return base; }");

        assertThat(vm.call("app", "g")).isEqualTo(1020 + 102);
    }

    /// An importer outside the batch that takes a replaced function as a value holds that value in its linkage,
    /// where no round trip rebuilds it: the value's slot is kept and runs the new code.
    @Test
    void anImporterOutsideTheBatchHoldingAReplacedFunctionAsAValueRunsTheNewCode() {
        load(
                "lib: export fn f(n: i32) -> i32 { return n + 1; }",
                "app: import lib;\nexport fn g() -> i32 { let h = lib.f; return h(1); }");
        assertThat(vm.call("app", "g")).isEqualTo(2);

        reload("lib: export fn f(n: i32) -> i32 { return n + 100; }");

        assertThat(vm.call("app", "g")).isEqualTo(101);
    }

    @Test
    void anImporterOutsideTheBatchThatAChangeBreaksRefusesTheReloadTheVmUnchanged() {
        load(
                "lib: export var base = 1;\nexport fn f() -> i32 { return base; }",
                "app: import lib;\nexport fn g() -> i32 { return lib.f() + lib.base; }");
        var before = vm.save();

        assertThatThrownBy(() -> vm.reload(
                        sourcesOf("lib: export var base = true;\nexport fn f() -> bool {" + " return base; }")))
                .isInstanceOfSatisfying(
                        DefinitionsChangedException.class,
                        exception -> assertThat(exception.getMessage())
                                .contains("module 'app' uses 'lib.f', whose layout changed in the reload; reload 'app'"
                                        + " with it")
                                .contains("module 'app' uses 'lib.base', whose layout changed in the reload"));

        assertThat(vm.call("app", "g")).isEqualTo(2);
        assertThat(vm.save()).isEqualTo(before);
        VmInvariants.checkAfterReload(vm);
    }

    @Test
    void aBatchReplacesAModuleWithItsImporters() {
        load("lib: export fn f() -> i32 { return 1; }", "app: import lib;\nexport fn g() -> i32 { return lib.f(); }");
        reload(
                "lib: export fn f() -> bool { return true; }",
                "app: import lib;\nexport fn g() -> i32 { if lib.f() { return 7; } return 0; }");

        assertThat(vm.call("app", "g")).isEqualTo(7);
    }

    @Test
    void additionsAloneJoinAfterTheInstalledModules() {
        load("a: on hit(n: i32) { print(\"a${n}\"); }");
        reload("b: import a;\non hit(n: i32) { print(\"b${n}\"); }\nprint(\"b loaded\");");

        vm.raise("hit", 1);
        assertThat(printed).containsExactly("b loaded", "a1", "b1");
    }

    @Test
    void handlersOfAReplacedModuleKeepItsPosition() {
        load(
                "a: on hit(n: i32) { print(\"a${n}\"); }",
                "b: on hit(n: i32) { print(\"b${n}\"); }",
                "c: on hit(n: i32) { print(\"c${n}\"); }");
        reload("b: on hit(n: i32) { print(\"B${n}\"); }\non hit(n: i32) { print(\"B2\"); }");

        vm.raise("hit", 1);
        assertThat(printed).containsExactly("a1", "B1", "B2", "c1");
    }

    @Test
    void hostHandlesFollowKeptFunctionsAndTrapForChangedAndRemovedOnes() {
        load("""
                m: export fn kept() -> i32 { return 1; }
                export fn changed(n: i32) -> i32 { return n; }
                export fn removed() -> i32 { return 3; }
                """);
        var kept = vm.function("m", "kept", IntSupplier.class);
        var changed = vm.function("m", "changed", IntUnaryOperator.class);
        var removed = vm.function("m", "removed", IntSupplier.class);
        reload("m: export fn kept() -> i32 { return 10; }\nexport fn changed(n: bool) -> i32 { return 2; }");

        assertThat(kept.getAsInt()).isEqualTo(10);
        assertUnavailableValue(() -> changed.applyAsInt(1));
        assertUnavailableValue(removed::getAsInt);
        assertThat(vm.call("m", "changed", true)).isEqualTo(2);
    }

    /// The host call site of an exported function taking and returning a struct targets its host bridge
    /// `f$host` (milestone 4 design 8.3): a reload keeps it, retargeted to the new version's bridge, when the
    /// signature's deep fingerprint is unchanged, and retires it otherwise.
    @Test
    void hostHandlesOfBridgedFunctionsFollowTheNewBridgeOrTrap() {
        load("""
                m: export fn shift(p: vec3, steps: i32) -> vec3 { return vec3(p.x + f32(steps), p.y, p.z); }
                export fn changed(p: vec3, steps: i32) -> vec3 { return p; }
                """);
        var shift = vm.function("m", "shift", CallbackFixtures.PositionShift.class);
        var changed = vm.function("m", "changed", CallbackFixtures.PositionShift.class);
        assertThat(shift.shift(new CallbackFixtures.Spot(1, 2, 3), 4)).isEqualTo(new CallbackFixtures.Spot(5, 2, 3));

        reload("""
                m: export fn shift(p: vec3, steps: i32) -> vec3 { return vec3(p.x, p.y + f32(steps), p.z); }
                export fn changed(p: vec3, steps: f32) -> vec3 { return p; }
                """);

        assertThat(shift.shift(new CallbackFixtures.Spot(1, 2, 3), 4)).isEqualTo(new CallbackFixtures.Spot(1, 6, 3));
        assertUnavailableValue(() -> changed.shift(new CallbackFixtures.Spot(1, 2, 3), 4));
    }

    /// Type safety (B5, 11.2): the state's function values taking a struct whose layout changed, of a named
    /// function and of a lambda, are rebuilt against the new code, whose methods take the new layout; the old
    /// slots, whose methods take the old one, are retired and reported.
    @Test
    void functionValuesTakingAStructWhoseLayoutChangedRunTheNewCode() {
        load("""
                m: struct Damage { amount: i32 }
                fn score(d: Damage) -> i32 { return d.amount; }
                var named: fn(Damage) -> i32 = score;
                var lambda: fn(Damage) -> i32 = fn(d: Damage) => d.amount * 10;
                export fn run() -> i32 { return named(Damage { amount: 2 }) + lambda(Damage { amount: 3 }); }
                """);
        assertThat(vm.call("m", "run")).isEqualTo(32);

        var report = reload("""
                m: struct Damage { kind: i32 = 100, amount: i32 }
                fn score(d: Damage) -> i32 { return d.amount + d.kind; }
                var named: fn(Damage) -> i32 = score;
                var lambda: fn(Damage) -> i32 = fn(d: Damage) => d.amount * 10;
                export fn run() -> i32 { return named(Damage { amount: 2 }) + lambda(Damage { amount: 3 }); }
                """);

        assertThat(vm.call("m", "run")).isEqualTo(132);
        assertThat(report)
                .containsExactly(
                        new Mismatch.FunctionMissing(
                                "m.score",
                                "fn(m.Damage) -> i32",
                                "was retired by a reload: its layout changed",
                                "<held by Java>"),
                        new Mismatch.FunctionMissing(
                                "m.<module initialiser>.<lambda>",
                                "fn(m.Damage) -> i32",
                                "was retired by a reload: its layout changed",
                                "<held by Java>"));
    }

    @Test
    void javaHeldFunctionsRunTheNewCodeOrTrapWhenTheirLayoutChanged() {
        load("""
                m: struct Damage { amount: i32 }
                var hits = [Damage { amount: 3 }];
                fn ping() { print("ping"); }
                export fn arm() {
                    let list = hits;
                    host.keeper.keep(ping);
                    host.keeper.keep(fn() => print("${list.length} ${list[0].amount}"));
                }
                """);
        vm.call("m", "arm");
        var report = reload("""
                m: struct Damage { kind: i32 = 7, amount: i32 }
                var hits = [Damage { amount: 3 }];
                fn ping() { print("pong"); }
                export fn arm() {
                    let list = hits;
                    host.keeper.keep(ping);
                    host.keeper.keep(fn() => print("${list.length} ${list[0].amount}"));
                }
                """);

        ((CallbackFixtures.Callback) keeper.at(0)).run();
        assertUnavailable(((CallbackFixtures.Callback) keeper.at(1))::run);
        assertThat(printed).containsExactly("pong");
        assertThat(report)
                .containsExactly(new Mismatch.FunctionMissing(
                        "m.arm.<lambda>", "fn()", "was retired by a reload: its layout changed", "<held by Java>"));
    }

    /// Amendment 66: a Java-held lambda whose body changed is of a new identity, so its slot is retired, and
    /// the report lists it as it lists one retired because its layout changed.
    @Test
    void aJavaHeldLambdaWhoseBodyChangedTrapsAndIsReported() {
        load("m: export fn arm() { host.keeper.keep(fn() => print(\"old\")); }");
        vm.call("m", "arm");

        var report = reload("m: export fn arm() { host.keeper.keep(fn() => print(\"new\")); }");

        assertUnavailable(((CallbackFixtures.Callback) keeper.at(0))::run);
        assertThat(report)
                .containsExactly(new Mismatch.FunctionMissing(
                        "m.arm.<lambda>",
                        "fn()",
                        "was retired by a reload: it is not in the current code",
                        "<held by Java>"));
        assertThat(printed).isEmpty();
    }

    @Test
    void aReloadDuringACallIsRefused() {
        vm.defineFunction("probe.reload", CallbackFixtures.Callback.class, () -> vm.reload(sourcesOf("m: var x = 2;")));
        load("m: export fn run() { probe.reload(); }");

        assertThatThrownBy(() -> vm.call("m", "run"))
                .rootCause()
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("only between calls");
    }

    @Test
    void installRefusesAModuleCompiledForAReloadAndTheReverse() {
        var forReload = engine.compileReload(sourcesOf("m: var x = 1;"), vm.definitions());
        var plain = engine.compileAll(sourcesOf("m: var x = 1;"), vm.definitions());

        assertThatThrownBy(() -> vm.install(forReload.getFirst()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("module 'm' was compiled for a reload; install it with installReload");
        assertThatThrownBy(() -> vm.installReload(plain, Migration.DEFAULT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("module 'm' was not compiled for a reload; compile it with compileReload");
    }

    @Test
    void aFailedReloadLeavesTheVmAsItWas() {
        load("m: var x = 1;\nexport fn get() -> i32 { return x; }");
        var get = vm.function("m", "get", IntSupplier.class);
        var save = vm.save();
        var slots = VmInvariants.slotsOf(vm);

        assertThatThrownBy(() -> vm.reload(
                        sourcesOf("m: var x = 1;\nvar y = 1 / (x - 1);\nexport fn get() -> i32 { return y; }")))
                .isInstanceOf(ScriptTrap.class);

        assertThat(vm.save()).isEqualTo(save);
        VmInvariants.checkAfterReload(vm, slots);
        assertThat(get.getAsInt()).isEqualTo(1);
        reload("m: var x = 1;\nvar y = x + 1;\nexport fn get() -> i32 { return y; }");
        assertThat(get.getAsInt()).isEqualTo(2);
    }

    @Test
    void anImportCycleThroughAnInstalledModuleIsE0304() {
        load("a: export fn f() -> i32 { return 1; }", "b: import a;\nexport fn g() -> i32 { return a.f(); }");

        assertThatThrownBy(() -> engine.compileReload(
                        sourcesOf("a: import b;\nexport fn f() -> i32 { return 1; }"), vm.definitions()))
                .isInstanceOfSatisfying(
                        CompilationException.class,
                        exception -> assertThat(exception.diagnostics())
                                .singleElement()
                                .satisfies(diagnostic -> {
                                    assertThat(diagnostic.code()).isEqualTo("E0304");
                                    assertThat(diagnostic.message())
                                            .startsWith("modules 'a' and 'b' import each other");
                                }));
    }

    /// R2-S6: a lambda the state holds whose new version captures the same locals in another order is substituted,
    /// each capture bound by name.
    @Test
    void aSubstitutedLambdaWhoseCapturesSwappedBindsThemByName() {
        load("""
                m: fn make(a: string, b: string) -> fn() -> string { return fn() => a + b; }
                var f = make("x", "y");
                export fn run() -> string { return f(); }
                """);
        var report = reload("""
                m: fn make(a: string, b: string) -> fn() -> string { return fn() => "${b}-${a}"; }
                var f = make("x", "y");
                export fn run() -> string { return f(); }
                """);

        assertThat(vm.call("m", "run")).isEqualTo("y-x");
        assertThat(report)
                .containsExactly(
                        new Mismatch.LambdaSubstituted("m.make.<lambda>#1", "m.make.<lambda>#1", true),
                        new Mismatch.FunctionMissing(
                                "m.make.<lambda>",
                                "fn() -> string",
                                "was retired by a reload: it is not in the current code",
                                "<held by Java>"));
    }

    /// S8: a slot kept through a substitution takes the identity of the lambda it binds to, so the VM's save
    /// restores with the same code under a migration that fails every mismatch.
    @Test
    void aReloadedStateRestoresWithTheSameCodeWithoutAnyMismatch() {
        load("""
                m: fn make(n: i32) -> fn() -> i32 { return fn() => n; }
                var f = make(4);
                export fn run() -> i32 { return f(); }
                """);
        reload("""
                m: fn make(n: i32) -> fn() -> i32 { return fn() => n * 10; }
                var f = make(4);
                export fn run() -> i32 { return f(); }
                """);
        var restored = newVm(new ArrayList<>());

        var report = restored.restore(
                SavedVm.parse(vm.save()),
                engine.compileAll(sourcesOf(current.values().toArray(String[]::new)), restored.definitions()),
                _ -> Resolution.fail());

        assertThat(report).isEmpty();
        assertThat(restored.call("m", "run")).isEqualTo(40);
    }

    /// R2-S2: subscriptions whose handler is a function of a module outside the batch keep their identity, so
    /// the frozen copies Java holds of lambdas capturing their handles cancel them after a reload: one of the
    /// kept module, and one of the replaced module whose lambda is unchanged, its slot kept.
    @Test
    void aJavaHeldFrozenCopyOfASubscriptionHandleStillCancelsItAfterAReload() {
        var replaced = """
                m: import a;
                var other = events.hit.subscribe(a.onHit);
                export fn arm() { let s = other; host.keeper.keep(fn() => s.cancel()); }
                export fn version() -> i32 { return %d; }
                """;
        load("""
                a: export fn onHit(n: i32) { print("a ${n}"); }
                var sub = events.hit.subscribe(onHit);
                export fn arm() { let s = sub; host.keeper.keep(fn() => s.cancel()); }
                """, replaced.formatted(1));
        vm.call("a", "arm");
        vm.call("m", "arm");
        reload(replaced.formatted(2));

        vm.raise("hit", 1);
        ((CallbackFixtures.Callback) keeper.at(0)).run();
        vm.raise("hit", 2);
        ((CallbackFixtures.Callback) keeper.at(1)).run();
        vm.raise("hit", 3);

        assertThat(vm.call("m", "version")).isEqualTo(2);
        assertThat(printed).containsExactly("a 1", "a 1", "a 2");
        checkReloaded();
    }

    /// R2-S2: a subscription keeps its identity: the handle a module outside the batch holds cancels it after the
    /// reload, and until then it runs its handler's new code.
    @Test
    void aSubscriptionHandleStillCancelsItsSubscriptionAfterAReload() {
        load(
                "m: export var sub = events.hit.subscribe(fn(n: i32) => print(\"old ${n}\"));",
                "a: import m;\nexport fn stop() { m.sub.cancel(); }");
        reload("m: export var sub = events.hit.subscribe(fn(n: i32) => print(\"new ${n}\"));");

        vm.raise("hit", 1);
        vm.call("a", "stop");
        vm.raise("hit", 2);
        assertThat(printed).containsExactly("new 1");
        checkReloaded();
    }

    /// S9: the batch's modules initialise in dependency order, replaced and added alike, each new variable in
    /// declaration order.
    /// Amendment 68: writable host variables take the round trip's values, so what the script wrote to them, a
    /// computed string and a struct included, reads the same after a reload, from the script and from Java.
    @Test
    void writableHostVariablesKeepWhatTheScriptWroteAcrossAReload() {
        var module = """
                m: var names = ["a"];
                export fn change() {
                    gold = 7;
                    player.name = "player ${gold}";
                    names.add(player.name);
                    spot = vec3 { x: 1.0, y: 2.0, z: 3.0 };
                }
                export fn show() -> string { return "${gold} ${player.name} ${names.length} ${spot.y}"; }
                """;
        load(module);
        vm.call("m", "change");

        reload(module.replace("${spot.y}", "${spot.z}"));

        assertThat(vm.call("m", "show")).isEqualTo("7 player 7 2 3.0");
        assertThat(vm.variable("player.name").get()).isEqualTo("player 7");
        assertThat(vm.variable("spot").get()).isEqualTo(new CallbackFixtures.Spot(1, 2, 3));
    }

    /// S1 (plan amendment 137): a reload's subscriptions never leave their registries (R2-S2), so that an event a
    /// new initialiser raises reaches every kept subscription, the reloaded module's own included, with its new
    /// code, and the declared handlers of the modules outside the batch; the reloaded module's declared handlers
    /// join after its initialisers, as on a restore. A restore differs
    /// (`RestoreTest.aRaiseInANewInitialiserReachesOnlyTheSubscriptionsListedSoFar`).
    @Test
    void aRaiseInANewInitialiserReachesEveryKeptSubscription() {
        load(
                "m: let s1 = events.hit.subscribe(fn(n: i32) => print(\"m.s1\"));\non hit(n: i32) {}",
                "o: let os = events.hit.subscribe(fn(n: i32) => print(\"o\"));\non hit(n: i32) { print(\"o.on\"); }");

        reload("""
                m:
                let s1 = events.hit.subscribe(fn(n: i32) => print("m.s1"));
                let s2 = events.hit.subscribe(fn(n: i32) => print("m.s2"));
                on hit(n: i32) { print("m.on v2"); }
                var raised = raise();
                fn raise() -> i32 { events.hit.raise(1); return 1; }
                """);

        assertThat(printed).containsExactly("m.s1", "m.s2", "o.on", "o");
        printed.clear();
        vm.raise("hit", 2);
        assertThat(printed).containsExactly("m.on v2", "m.s1", "m.s2", "o.on", "o");
    }

    /// A struct whose layout changes reaches a module outside the batch only through the type of a function-typed
    /// field of a struct it holds: the deep layout fingerprints of the functions it uses change, so the reload
    /// refuses (HR3), the VM unchanged.
    @Test
    void aLayoutChangeReachingAnImporterOnlyThroughAFunctionTypedFieldIsRefused() {
        load("""
                a:
                export struct P { x: i32 }
                export struct H { f: fn(P) -> i32 }
                fn get(p: P) -> i32 { return p.x; }
                export fn holder() -> H { return H { f: get }; }
                export fn use(h: H) -> i32 { return h.f(P { x: 1 }); }
                """, """
                b:
                import a;
                var h = a.holder();
                export fn run() -> i32 { return a.use(h); }
                """);
        var save = vm.save();
        var slots = VmInvariants.slotsOf(vm);

        assertThatThrownBy(() -> vm.reload(sourcesOf("""
                        a:
                        export struct P { y: i32, x: i32 }
                        export struct H { f: fn(P) -> i32 }
                        fn get(p: P) -> i32 { return p.x + p.y; }
                        export fn holder() -> H { return H { f: get }; }
                        export fn use(h: H) -> i32 { return h.f(P { y: 5, x: 2 }); }
                        """)))
                .isInstanceOf(DefinitionsChangedException.class)
                .hasMessageContaining("module 'b' uses 'a.holder', whose layout changed in the reload");

        VmInvariants.checkAfterReload(vm, slots);
        assertThat(vm.save()).isEqualTo(save);
        assertThat(vm.call("b", "run")).isEqualTo(1);
    }

    /// The same, the function-typed field being one of the importer's own struct, which names the changed struct
    /// through its module: `fn(a.P) -> i32`.
    @Test
    void aLayoutChangeReachingAnImporterOnlyThroughItsOwnFunctionTypedFieldIsRefused() {
        load("""
                a:
                export struct P { x: i32 }
                export fn get(p: P) -> i32 { return p.x; }
                export fn use(f: fn(P) -> i32) -> i32 { return f(P { x: 1 }); }
                """, """
                b:
                import a;
                struct H { f: fn(a.P) -> i32 }
                var h = H { f: a.get };
                export fn run() -> i32 { return a.use(h.f); }
                """);
        var save = vm.save();
        var slots = VmInvariants.slotsOf(vm);

        assertThatThrownBy(() -> vm.reload(sourcesOf("""
                        a:
                        export struct P { y: i32, x: i32 }
                        export fn get(p: P) -> i32 { return p.x + p.y; }
                        export fn use(f: fn(P) -> i32) -> i32 { return f(P { y: 5, x: 2 }); }
                        """)))
                .isInstanceOf(DefinitionsChangedException.class)
                .hasMessageContaining("module 'b' uses 'a.P', whose layout changed in the reload");

        VmInvariants.checkAfterReload(vm, slots);
        assertThat(vm.save()).isEqualTo(save);
        assertThat(vm.call("b", "run")).isEqualTo(1);
    }

    @Test
    void initialisersRunInBatchDependencyOrder() {
        load("b: var x = 1;");
        reload(
                "b: import c;\nvar x = 1;\nvar y = c.say(\"b.y\");\nvar z = c.say(\"b.z\");",
                "c: export fn say(text: string) -> i32 { print(text); return 0; }\nprint(\"c\");");

        assertThat(printed).containsExactly("c", "b.y", "b.z");
    }

    /// A function value the state holds whose function a reload removes, answered `unavailable`, keeps its own
    /// description through later reloads, also when another reload retires another function of the same name
    /// and another type (design B5).
    @Test
    void valuesRetiredByTwoReloadsKeepTheirOwnDescriptions() {
        Migration unavailable = mismatch -> mismatch instanceof Mismatch.FunctionMissing
                ? Resolution.unavailable()
                : Migration.DEFAULT.resolve(mismatch);
        load("m: fn seven() -> i32 { return 7; }\nvar kept: fn() -> i32 = seven;");
        reload(unavailable, """
                m: fn seven() -> bool { return true; }
                var kept: fn() -> i32 = fn() => 0;
                var later: fn() -> bool = seven;
                export fn callKept() -> i32 { return kept(); }
                export fn callLater() -> bool { return later(); }
                """);
        reload(unavailable, """
                m: var kept: fn() -> i32 = fn() => 0;
                var later: fn() -> bool = fn() => false;
                export fn callKept() -> i32 { return kept(); }
                export fn callLater() -> bool { return later(); }
                """);

        assertUnavailableValue(() -> vm.call("m", "callKept"));
        assertUnavailableValue(() -> vm.call("m", "callLater"));
    }

    /// `compileReload` runs on another thread against a snapshot of the definitions; the VM's thread installs.
    @Test
    void compileReloadRunsOnAnotherThread() throws Exception {
        load("m: export fn f() -> i32 { return 1; }");
        var definitions = vm.definitions();
        var compiled = new ArrayList<CompiledModule>();
        var thread = Thread.ofPlatform()
                .start(() -> compiled.addAll(
                        engine.compileReload(sourcesOf("m: export fn f() -> i32 { return 2; }"), definitions)));
        thread.join();

        vm.installReload(compiled, Migration.DEFAULT);
        remember("m: export fn f() -> i32 { return 2; }");
        checkReloaded();
        assertThat(vm.call("m", "f")).isEqualTo(2);
    }

    /// SP3: while the state is matched, the migration cannot use the VM.
    @Test
    void aMigrationCannotUseTheVmWhileTheStateIsMatched() {
        load("m: fn make(n: i32) -> fn() -> i32 { return fn() => n; }\nvar f = make(4);\n"
                + "export fn run() -> i32 { return f(); }");
        var refused = new ArrayList<Throwable>();
        reload(
                mismatch -> {
                    try {
                        vm.call("m", "run");
                    } catch (IllegalStateException expected) {
                        refused.add(expected);
                    }
                    return Migration.DEFAULT.resolve(mismatch);
                },
                "m: fn make(n: i32) -> fn() -> i32 { return fn() => n + 1; }\nvar f = make(4);\n"
                        + "export fn run() -> i32 { return f(); }");

        assertThat(refused).singleElement().isInstanceOf(IllegalStateException.class);
        assertThat(vm.call("m", "run")).isEqualTo(5);
    }

    /// A coroutine of a function the reload leaves as it was keeps its frame, now resumed by the new version of its
    /// module's class: a function it calls runs its new code, and the coroutine's locals go on.
    @Test
    void aCoroutineOfAnUnchangedFunctionKeepsRunningInTheNewCode() {
        var counting = """
                coroutine fn count() {
                    var n = 0;
                    while n < 3 {
                        wait next;
                        n += 1;
                        print("${label()} ${n}");
                    }
                }
                export fn begin() {
                    start count();
                }
                """;
        load("m: fn label() -> string { return \"old\"; }\n" + counting);
        vm.call("m", "begin");
        vm.advance(FRAME);

        var report = reload("m: fn label() -> string { return \"new\"; }\n" + counting);
        vm.advance(FRAME);
        vm.advance(FRAME);

        assertThat(report).isEmpty();
        assertThat(printed).containsExactly("old 1", "new 2", "new 3");
        VmInvariants.check(vm);
    }

    /// A reset coroutine that was joining an owned child cancels the child: the child's code never runs again,
    /// and the owner restarts in the new code.
    @Test
    void aResetOfACoroutineJoiningAnOwnedChildCancelsTheChild() {
        var child = """
                coroutine fn child() -> i32 {
                    wait next;
                    print("child finished");
                    return 1;
                }
                export fn begin() {
                    start owner();
                }
                """;
        load("m:\n" + child + "coroutine fn owner() {\n    let r = wait child();\n    print(r);\n}\n");
        vm.call("m", "begin");

        reload(
                _ -> Resolution.reset(),
                "m:\n" + child + "coroutine fn owner() {\n    wait next;\n    print(\"again\");\n}\n");
        vm.advance(FRAME);
        vm.advance(FRAME);

        assertThat(printed).containsExactly("again");
        assertThat(VmInvariants.liveCoroutines(vm)).isZero();
        VmInvariants.check(vm);
    }
}
