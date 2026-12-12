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

/// Milestone 7 design 11, plan step 8: `vm.reload` and `installReload` replace and add modules in a live VM. After
/// every successful reload the VM's invariants hold ([VmInvariants#checkAfterReload(Vm)]), and its save restores
/// into a new VM with the current code and saves again to the same bytes.
class HotReloadTest {

    private static final Engine ENGINE = Engine.builder()
            .declareEvent("hit", ScriptType.I32)
            .declareClass(CallbackFixtures.Callback.class)
            .declareClass(CallbackFixtures.IntCheck.class)
            .declareClass(CallbackFixtures.Keeper.class)
            .build();

    private final List<String> printed = new ArrayList<>();
    private final CallbackFixtures.Keeper keeper = new CallbackFixtures.Keeper();
    private final Vm vm = newVm(printed);

    /// The current source of each module, by name, in position order.
    private final Map<String, String> current = new LinkedHashMap<>();

    private Vm newVm(List<String> output) {
        var newVm = ENGINE.newVm(output::add);
        newVm.defineReadOnlyVariable("host.keeper", ScriptType.of(CallbackFixtures.Keeper.class), keeper);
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
        var report = vm.reload(sourcesOf(sources), migration);
        remember(sources);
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
                ENGINE.compileAll(sourcesOf(current.values().toArray(String[]::new)), restored.definitions()));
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
                .singleElement()
                .isInstanceOfSatisfying(
                        Mismatch.FunctionMissing.class,
                        missing ->
                                assertThat(missing.reason()).isEqualTo("was retired by a reload: its layout changed"));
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
        var forReload = ENGINE.compileReload(sourcesOf("m: var x = 1;"), vm.definitions());
        var plain = ENGINE.compileAll(sourcesOf("m: var x = 1;"), vm.definitions());

        assertThatThrownBy(() -> vm.install(forReload.getFirst()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("module 'm' was compiled for a reload; install it with installReload");
        assertThatThrownBy(() -> vm.installReload(plain, Migration.DEFAULT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("module 'm' was not compiled for a reload; compile it with compileReload");
    }

    @Test
    void reloadOfGlobalDefinitionsIsRefusedForNow() {
        load("m: export global fn twice(n: i32) -> i32 { return n * 2; }");
        var before = vm.save();

        assertThatThrownBy(() -> vm.reload(sourcesOf("m: export global fn twice(n: i32) -> i32 { return n; }")))
                .isInstanceOf(DefinitionsChangedException.class)
                .hasMessageContaining("reloading a module that publishes, replaces a host function or holds a"
                        + " published struct variable comes later");
        assertThatThrownBy(() -> vm.reload(sourcesOf("n: export global var g = 1;")))
                .isInstanceOf(DefinitionsChangedException.class);
        assertThat(vm.evaluate("twice(4)")).isEqualTo(8);
        assertThat(vm.save()).isEqualTo(before);
    }

    @Test
    void aFailedReloadLeavesTheVmUnusableUntilRollbackExists() {
        load("m: var x = 1;");

        assertThatThrownBy(() -> vm.reload(sourcesOf("m: var x = 1;\nvar y = 1 / (x - 1);")))
                .isInstanceOf(ScriptTrap.class);
        assertThatThrownBy(vm::save)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("this VM's reload failed; create a new VM");
    }

    @Test
    void anImportCycleThroughAnInstalledModuleIsE0304() {
        load("a: export fn f() -> i32 { return 1; }", "b: import a;\nexport fn g() -> i32 { return a.f(); }");

        assertThatThrownBy(() -> ENGINE.compileReload(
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
        assertThat(report).singleElement().isInstanceOf(Mismatch.LambdaSubstituted.class);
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
                ENGINE.compileAll(sourcesOf(current.values().toArray(String[]::new)), restored.definitions()),
                _ -> Resolution.fail());

        assertThat(report).isEmpty();
        assertThat(restored.call("m", "run")).isEqualTo(40);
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
                        ENGINE.compileReload(sourcesOf("m: export fn f() -> i32 { return 2; }"), definitions)));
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
}
