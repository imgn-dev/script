package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import be.imgn.script.CompilationException;
import be.imgn.script.ConsoleResult;
import be.imgn.script.Diagnostic;
import be.imgn.script.Engine;
import be.imgn.script.Metering;
import be.imgn.script.ResourceLimits;
import be.imgn.script.SavedVm;
import be.imgn.script.ScriptTrap;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.TrapKind;
import be.imgn.script.Vm;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.semantics.ExpectedResult;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.EnumSource;

/// The console (milestone 9 design 5): snippets of any result type, shown as inspection text, in the global scope or
/// in a module's, where they reach its private names; their traps, budgets and faults; and the VM cache of the
/// snippets in a module's scope, purged when the installation they link ends.
@ParameterizedClass
@EnumSource(Metering.class)
class ConsoleTest {

    private static final String LIB = """
            export fn bonus() -> i32 { return 5; }
            export fn boom() -> i32 { return 1 / 0; }
            """;

    private static final String COMBAT = """
            import lib;
            struct Enemy {
                hp: i32,

                fn doubled(self) -> i32 { return self.hp * 2; }

                operator +(self, other: Enemy) -> Enemy { return Enemy { hp: self.hp + other.hp }; }
            }
            enum Hit { Miss, Damage(i32) }
            let limit = 3;
            var hits = 0;
            var enemies = [Enemy { hp: 10 }];
            var name = "goblin";
            fn damage(enemy: Enemy) -> i32 { return enemy.hp - limit; }
            fn strike(hit: Hit) -> i32 { return match hit { Hit.Miss => 0, Hit.Damage(n) => n }; }
            fn spin() { while true { hits += 1; } }
            fn odd() -> i32 { return 1; print("never"); }
            export fn count() -> i32 { return hits; }
            """;

    private final Metering metering;
    private final Engine engine;

    ConsoleTest(Metering metering) {
        this.metering = metering;
        engine =
                metering.builder().defineConstant("gravity", ScriptType.I32, 10).build();
    }

    // The global scope.

    /// A global console line shows a value of any type, a collection or a sum value included, and `()` without one.
    @Test
    void aGlobalLineShowsAValueOfAnyType() {
        var vm = newVm();

        assertThat(vm.console("[1, 2, 3]")).isEqualTo(new ConsoleResult("List<i32>", "[1, 2, 3]"));
        assertThat(vm.console("gravity * 2")).isEqualTo(new ConsoleResult("i32", "20"));
        assertThat(vm.console("Some(\"a\")")).isEqualTo(new ConsoleResult("Option<string>", "Some(\"a\")"));
        assertThat(vm.console("var x = 1;")).isEqualTo(new ConsoleResult("()", "()"));
        VmInvariants.check(vm);
    }

    @Test
    void aGlobalLineWithErrorsThrowsItsDiagnostics() {
        var vm = newVm();

        var thrown = catchThrowableOfType(CompilationException.class, () -> vm.console("fn f() {}"));

        assertThat(thrown.diagnostics()).extracting(Diagnostic::code).containsExactly("E0106");
        var untyped = catchThrowableOfType(CompilationException.class, () -> vm.console("null"));
        assertThat(untyped.diagnostics()).extracting(Diagnostic::code).containsExactly("E0254");
    }

    // A module's scope.

    /// A line in a module's scope reads and assigns its private variables.
    @Test
    void aModuleLineReadsAndWritesPrivateVariables() {
        var vm = loaded();

        assertThat(vm.console("combat", "hits += 2; hits")).isEqualTo(new ConsoleResult("i32", "2"));
        assertThat(vm.console("combat", "name = name + \"!\"; name"))
                .isEqualTo(new ConsoleResult("string", "\"goblin!\""));
        assertThat(vm.call("combat", "count")).isEqualTo(2);
        assertThat(vm.evaluateInModule("combat", "hits * 10")).isEqualTo(20);
        assertThat(vm.evaluateInModule("combat", "limit")).isEqualTo(3);
        VmInvariants.check(vm);
    }

    /// A line in a module's scope calls its private functions, methods and operators, constructs and matches its
    /// types, takes its functions as values, and sees its imports and the global scope.
    @Test
    void aModuleLineCallsPrivateFunctionsAndUsesPrivateTypes() {
        var vm = loaded();

        assertThat(vm.console("combat", "damage(Enemy { hp: 7 })")).isEqualTo(new ConsoleResult("i32", "4"));
        assertThat(vm.console("combat", "Enemy { hp: 2 }.doubled()")).isEqualTo(new ConsoleResult("i32", "4"));
        assertThat(vm.console("combat", "Enemy { hp: 2 } + Enemy { hp: 3 }"))
                .isEqualTo(new ConsoleResult("Enemy", "Enemy { hp: 5 }"));
        assertThat(vm.console("combat", "strike(Hit.Damage(6))")).isEqualTo(new ConsoleResult("i32", "6"));
        assertThat(vm.console("combat", "match Hit.Miss { Hit.Miss => 1, Hit.Damage(n) => n }"))
                .isEqualTo(new ConsoleResult("i32", "1"));
        assertThat(vm.console("combat", "let f = damage; f(Enemy { hp: 4 })")).isEqualTo(new ConsoleResult("i32", "1"));
        assertThat(vm.console("combat", "lib.bonus() + gravity")).isEqualTo(new ConsoleResult("i32", "15"));
        assertThat(vm.console("combat", "let f = fn(n: i32) => n + limit; f(1) + f(2)"))
                .isEqualTo(new ConsoleResult("i32", "9"));
        assertThat(vm.console("combat", "(fn(n: i32) => damage(Enemy { hp: n }))(5)"))
                .isEqualTo(new ConsoleResult("i32", "2"));
        assertThat(vm.console("combat", "match enemies.find(fn(e) => e.hp > limit) { Some(e) => e.hp, None => 0 }"))
                .isEqualTo(new ConsoleResult("i32", "10"));
        VmInvariants.check(vm);
    }

    /// Console results of a list, a struct, a sum value, `()` and a scalar, as inspection text.
    @Test
    void aModuleLineShowsItsResultAsInspectionText() {
        var vm = loaded();

        assertThat(vm.console("combat", "enemies")).isEqualTo(new ConsoleResult("List<Enemy>", "[Enemy { hp: 10 }]"));
        assertThat(vm.console("combat", "enemies[0]")).isEqualTo(new ConsoleResult("Enemy", "Enemy { hp: 10 }"));
        assertThat(vm.console("combat", "Hit.Damage(3)")).isEqualTo(new ConsoleResult("Hit", "Hit.Damage(3)"));
        assertThat(vm.console("combat", "hits = 1;")).isEqualTo(new ConsoleResult("()", "()"));
        assertThat(vm.console("combat", "limit")).isEqualTo(new ConsoleResult("i32", "3"));
        VmInvariants.check(vm);
    }

    /// The module's own warnings never reach a line's diagnostics; a line's errors are those of a snippet: E0216
    /// for a `let`, E0110 for a type, E0309 for `subscribe`, E0294 for a stored lambda.
    @Test
    void aModuleLineReportsOnlyItsOwnDiagnostics() {
        var vm = loaded();

        assertThat(errorCodes(vm, "limit = 4;")).containsExactly("E0216");
        assertThat(errorCodes(vm, "struct Boss { hp: i32 }")).containsExactly("E0110");
        assertThat(errorCodes(vm, "let f = fn(x: i32) => x + limit; let g = f; g(1)"))
                .containsExactly("E0294");
        assertThat(errorCodes(vm, "hits = \"x\";"))
                .as("a type error, and none of the module's warnings")
                .containsExactly("E0210");
        var clean = runtimeOf(vm).compileInModule("combat", Source.of("line", "hits"), ExpectedResult.CONSOLE);
        assertThat(clean.diagnostics()).as("the module's own warnings").isEmpty();
    }

    @Test
    void aModuleLineCannotSubscribe() {
        var vm = Metering.UNMETERED
                .builder()
                .declareEvent("tick", ScriptType.F32)
                .build()
                .newVm(_ -> {});
        vm.load(Source.of("clock.script", "fn onTick(dt: f32) {}\n"));

        assertThat(errorCodes(vm, "clock", "events.tick.subscribe(onTick);")).containsExactly("E0309");
    }

    @Test
    void anUnknownModuleIsRefused() {
        var vm = loaded();

        assertThatThrownBy(() -> vm.console("nowhere", "1"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("no module named 'nowhere' is installed");
        assertThatThrownBy(() -> vm.evaluateInModule("nowhere", "1"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("no module named 'nowhere' is installed");
    }

    /// A module that publishes into the global scope rebuilds its scope for a line: the publications the VM holds
    /// are its own, so they do not conflict with the declarations that make them.
    @Test
    void aModuleThatPublishesHasAConsole() {
        var vm = newVm();
        vm.load(Source.of("waves.script", """
                export global fn spawnWave(size: i32) -> i32 { return size * wave; }
                export global const MAX_WAVE = 12;
                export global var wave = 2;
                export global struct Wave { size: i32 }
                var spawned = 0;
                """));

        assertThat(vm.console("waves", "spawned += spawnWave(3); spawned")).isEqualTo(new ConsoleResult("i32", "6"));
        assertThat(vm.console("waves", "Wave { size: MAX_WAVE }"))
                .isEqualTo(new ConsoleResult("Wave", "Wave { size: 12 }"));
        assertThat(vm.evaluateInModule("waves", "wave + MAX_WAVE")).isEqualTo(14);
        VmInvariants.check(vm);
    }

    // Coroutines (milestone 10 design 8).

    /// A line in a module's scope starts one of its coroutine functions, private or not, which the module starts:
    /// its handle shows as `<coroutine quests.intro>`, and the module's ticks run it. A global line cannot name
    /// one, and a line cannot `wait` (E0313).
    @Test
    void aModuleLineStartsACoroutineAndShowsItsHandle() {
        var printed = new ArrayList<String>();
        var vm = engine.newVm(printed::add);
        vm.load(Source.of("quests.script", """
                coroutine fn intro(name: string) {
                    wait next;
                    print("bye ${name}");
                }
                """));

        assertThat(vm.console("quests", "start intro(\"hero\")"))
                .isEqualTo(new ConsoleResult("Coroutine", "<coroutine quests.intro>"));
        assertThat(vm.inspect().coroutines())
                .extracting(coroutine ->
                        coroutine.function() + " from " + coroutine.module().orElseThrow())
                .containsExactly("quests.intro from quests");
        vm.advance(0.1f);
        assertThat(printed).containsExactly("bye hero");
        assertThat(vm.inspect().coroutines()).isEmpty();
        VmInvariants.check(vm);
        var global = catchThrowableOfType(CompilationException.class, () -> vm.console("start intro(\"x\")"));
        assertThat(global.diagnostics()).isNotEmpty();
        assertThat(errorCodes(vm, "quests", "wait next;")).containsExactly("E0313");
    }

    // Traps, faults and disabled modules.

    /// A trap in the module's function counts against the module; one in the line's own code against no module.
    @Test
    void aTrapInAModuleFunctionCountsAgainstTheModule() {
        var vm = loaded();

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.console("combat", "lib.boom()"));
        assertThat(trap.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
        assertThat(vm.faultCount("lib")).isEqualTo(1);

        assertThatThrownBy(() -> vm.console("combat", "hits / 0")).isInstanceOf(ScriptTrap.class);
        assertThat(vm.faultCount("combat")).isZero();
        VmInvariants.check(vm);
    }

    /// A trap in a line's own code, other than a budget trap, counts against no module, in a module's scope too: a
    /// mistake typed in a console does not bring the module closer to being disabled (plan amendment 18).
    @Test
    void aTrapInTheLinesOwnCodeCountsAgainstNoModule() {
        var vm = loaded();

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.console("combat", "1 / (limit - 3)"));

        assertThat(trap.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
        assertThat(trap.moduleName()).isEqualTo("<snippet>");
        assertThat(vm.faultCount("combat")).isZero();
        assertThat(vm.faultCount("lib")).isZero();
        VmInvariants.check(vm);
    }

    /// A line whose value follows a loop that never ends has a result no code writes: it runs, and leaves as the
    /// loop does, by a trap.
    @Test
    void aResultAfterALoopThatNeverEndsIsNeverWritten() {
        var vm = loaded();

        var global = catchThrowableOfType(
                ScriptTrap.class, () -> vm.console("var i = 3; while true { i = 10 / (i - 1); } i"));
        var inModule = catchThrowableOfType(
                ScriptTrap.class, () -> vm.console("combat", "hits = 3; while true { hits = 10 / (hits - 1); } hits"));

        assertThat(global.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
        assertThat(inModule.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
        assertThat(vm.console("combat", "hits").text()).isEqualTo("1");
        VmInvariants.check(vm);
    }

    /// On a metered engine, such a line traps when its budget is spent, as `evaluate` of the same text does.
    @Test
    void aResultAfterALoopThatNeverEndsTrapsOnTheBudget() {
        assumeTrue(metering == Metering.METERED);
        var vm = loaded();
        vm.setLimits(ResourceLimits.DEFAULT.withExecutionBudget(20_000));

        for (var line : List.of("while true {} 1", "var l = [1]; while true { l.add(1); } l")) {
            assertThat(catchThrowableOfType(ScriptTrap.class, () -> vm.console(line))
                            .kind())
                    .as(line)
                    .isEqualTo(TrapKind.EXECUTION_BUDGET_EXCEEDED);
            assertThat(catchThrowableOfType(ScriptTrap.class, () -> vm.console("combat", line))
                            .kind())
                    .as(line)
                    .isEqualTo(TrapKind.EXECUTION_BUDGET_EXCEEDED);
        }
        assertThat(catchThrowableOfType(ScriptTrap.class, () -> vm.evaluate("while true {} 1"))
                        .kind())
                .isEqualTo(TrapKind.EXECUTION_BUDGET_EXCEEDED);
        VmInvariants.check(vm);
    }

    /// A line in a module's scope runs on the module's budget: a budget trap in its own code names the module as
    /// the owner, and one in the module's function the module as the code that ran; each counts against it.
    @Test
    void aBudgetTrapCountsAgainstTheModule() {
        assumeTrue(metering == Metering.METERED);
        var vm = loaded();
        vm.setLimits(ResourceLimits.DEFAULT.withExecutionBudget(20_000));

        var inLine = catchThrowableOfType(ScriptTrap.class, () -> vm.console("combat", "while true { hits += 1; }"));
        assertThat(inLine.kind()).isEqualTo(TrapKind.EXECUTION_BUDGET_EXCEEDED);
        assertThat(inLine.budgetOwner()).contains("combat");
        assertThat(vm.faultCount("combat")).isEqualTo(1);

        var inFunction = catchThrowableOfType(ScriptTrap.class, () -> vm.console("combat", "spin();"));
        assertThat(inFunction.kind()).isEqualTo(TrapKind.EXECUTION_BUDGET_EXCEEDED);
        assertThat(inFunction.moduleName()).isEqualTo("combat");
        assertThat(vm.faultCount("combat")).isEqualTo(2);
        VmInvariants.check(vm);
    }

    /// In a disabled module a line runs and reaches its variables, and its calls of the module's functions, methods
    /// and operators trap `module disabled`; once enabled again, they run.
    @Test
    void aDisabledModulesCallsTrapFromTheConsole() {
        var vm = loaded();
        assertThat(vm.console("combat", "count()")).isEqualTo(new ConsoleResult("i32", "0"));
        vm.disableModule("combat");

        assertThat(vm.console("combat", "hits += 1; hits")).isEqualTo(new ConsoleResult("i32", "1"));
        for (var call : List.of(
                "count()",
                "damage(Enemy { hp: 7 })",
                "Enemy { hp: 2 }.doubled()",
                "(Enemy { hp: 2 } + Enemy { hp: 3 }).hp",
                "let f = damage; f(Enemy { hp: 4 })")) {
            var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.console("combat", call));
            assertThat(trap.kind()).as(call).isEqualTo(TrapKind.MODULE_DISABLED);
            assertThat(trap.moduleName()).as(call).isEqualTo("combat");
        }
        assertThat(vm.console("combat", "lib.bonus()")).isEqualTo(new ConsoleResult("i32", "5"));

        vm.enableModule("combat");
        assertThat(vm.console("combat", "damage(Enemy { hp: 7 })")).isEqualTo(new ConsoleResult("i32", "4"));
        assertThat(vm.console("combat", "Enemy { hp: 2 }.doubled()")).isEqualTo(new ConsoleResult("i32", "4"));
        assertThat(vm.console("combat", "count()")).isEqualTo(new ConsoleResult("i32", "1"));
        VmInvariants.check(vm);
    }

    // What the console keeps.

    /// A result's counted objects are released once shown: the counts and the VM's size hold no trace of them.
    @Test
    void aResultHoldsNothingOnceShown() {
        var vm = loaded();
        var sizeBefore = vm.size();

        vm.console("combat", "[enemies, enemies]");
        vm.console("combat", "[\"a\": [1, 2]]");
        vm.console("combat", "Some(\"a long string\")");
        vm.console("[1, 2, 3]");
        assertThatThrownBy(() -> vm.console("combat", "[1, 2][5]")).isInstanceOf(ScriptTrap.class);

        assertThat(vm.size()).isEqualTo(sizeBefore);
        VmInvariants.check(vm);
    }

    @Test
    void aRepeatedLineIsTakenFromTheCache() {
        var vm = loaded();
        var snippets = snippetsOf(vm);
        vm.console("combat", "hits");
        var loaders = snippets.cachedLoaders();

        vm.console("combat", "hits");

        assertThat(snippets.cachedLoaders()).isEqualTo(loaders);
        assertThat(snippets.cachedKeys()).hasSize(1);
    }

    /// A reload of a module purges the lines in its scope and those that link it, at once, so that its old loader
    /// is collectable; a reload of a module no line links purges nothing.
    @Test
    void aReloadPurgesTheLinesOfTheModuleItReplaces() throws InterruptedException {
        var vm = loaded();
        vm.load(Source.of("other.script", "export fn one() -> i32 { return 1; }\n"));
        var snippets = snippetsOf(vm);
        vm.console("combat", "hits");
        vm.console("combat", "lib.bonus()");
        vm.console("other", "one()");
        var oldLoader = new WeakReference<>(
                Objects.requireNonNull(runtimeOf(vm).module("combat")).loader());

        vm.reload(List.of(Source.of("other.script", "export fn one() -> i32 { return 2; }\n")));
        assertThat(snippets.cachedKeys()).extracting(key -> key.text()).containsExactly("hits", "lib.bonus()");

        vm.reload(List.of(Source.of("combat.script", COMBAT + "fn extra() {}\n")));
        assertThat(snippets.cachedKeys()).isEmpty();
        assertThat(SnippetUnloadingTest.collectUntil(() -> oldLoader.get() == null))
                .as("the replaced installation's class loader should be collected: no cached line holds it")
                .isTrue();
        assertThat(vm.console("combat", "hits")).isEqualTo(new ConsoleResult("i32", "0"));
        VmInvariants.check(vm);
    }

    /// A reload of an imported module purges the lines that link it.
    @Test
    void aReloadOfAnImportPurgesTheLinesThatLinkIt() {
        var vm = loaded();
        var snippets = snippetsOf(vm);
        vm.console("combat", "hits");
        vm.console("combat", "lib.bonus()");

        vm.reload(List.of(Source.of("lib.script", LIB.replace("return 5;", "return 6;"))));

        assertThat(snippets.cachedKeys()).extracting(key -> key.text()).containsExactly("hits");
        assertThat(vm.console("combat", "lib.bonus()")).isEqualTo(new ConsoleResult("i32", "6"));
    }

    @Test
    void aRestoredModuleHasAConsole() {
        var vm = loaded();
        vm.console("combat", "hits = 4;");
        var restored = newVm();

        restored.restore(
                SavedVm.parse(vm.save()),
                engine.compileAll(
                        List.of(Source.of("lib.script", LIB), Source.of("combat.script", COMBAT)),
                        restored.definitions()));

        assertThat(restored.console("combat", "hits")).isEqualTo(new ConsoleResult("i32", "4"));
        assertThat(restored.console("combat", "damage(Enemy { hp: 5 })")).isEqualTo(new ConsoleResult("i32", "2"));
        VmInvariants.check(restored);
    }

    private Vm loaded() {
        var vm = newVm();
        vm.load(Source.of("lib.script", LIB));
        var combat = vm.load(Source.of("combat.script", COMBAT));
        assertThat(combat.warnings()).extracting(Diagnostic::code).containsExactly("W0002");
        return vm;
    }

    private Vm newVm() {
        var vm = engine.newVm(_ -> {});
        if (metering == Metering.METERED) {
            vm.setLimits(ResourceLimits.NONE);
        }
        return vm;
    }

    private static List<String> errorCodes(Vm vm, String text) {
        return errorCodes(vm, "combat", text);
    }

    private static List<String> errorCodes(Vm vm, String moduleName, String text) {
        var thrown = catchThrowableOfType(CompilationException.class, () -> vm.console(moduleName, text));
        var codes = new ArrayList<String>();
        thrown.diagnostics().forEach(diagnostic -> codes.add(diagnostic.code()));
        return codes;
    }

    private static VmRuntime runtimeOf(Vm vm) {
        return ApiAccess.factory().runtimeOf(vm);
    }

    private static VmSnippets snippetsOf(Vm vm) {
        return runtimeOf(vm).snippets();
    }
}
