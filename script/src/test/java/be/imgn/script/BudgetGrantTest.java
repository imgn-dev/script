package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.function.IntSupplier;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;

/// Where a metered VM grants a share of its execution budget (milestone 8 design MT2, MT3): once per thing the
/// host does, never per thing a script can multiply. Each test runs work that fits the budget once and twice, but
/// not three times: three runs that each get a share all finish, three runs on one share trap.
class BudgetGrantTest {

    /// The budget of every test: `spin(400)` fits it twice, not three times (its loop is charged in chunks of 1 to
    /// 256 iterations, 511 in all).
    private static final long BUDGET = 1200;

    private static final int WORK = 400;

    private static final ResourceLimits LIMITS = ResourceLimits.NONE.withExecutionBudget(BUDGET);

    private static final Engine ENGINE = Engine.builder()
            .metering(true)
            .limits(LIMITS)
            .declareClass(CallbackFixtures.IntCheck.class)
            .declareClass(SaveFixtures.CheckBox.class)
            .build();

    private static final String LIBRARY = """
            export global fn spin(n: i32) -> i32 {
                var i = 0;
                while i < n {
                    i += 1;
                }
                return i;
            }
            """;

    @Test
    void eachOutermostEntryGetsAShare() {
        var vm = ENGINE.newVm(_ -> {});
        vm.load(source("library", LIBRARY));
        var spin = vm.function("library", "spin", IntUnaryOperator.class);
        var snippet = vm.snippet("spin(400)", IntSupplier.class);

        for (var run = 0; run < 3; run++) {
            assertThat(spin.applyAsInt(WORK)).isEqualTo(WORK);
            assertThat(vm.call("library", "spin", WORK)).isEqualTo(WORK);
            assertThat(snippet.getAsInt()).isEqualTo(WORK);
            assertThat(vm.evaluate("spin(400)")).isEqualTo(WORK);
        }
    }

    /// A Java callback that Java calls outside any call begins a call of its own, granted to no module (plan
    /// amendment 1.4).
    @Test
    void aJavaCallbackCalledOutsideACallGetsAShare() {
        var vm = ENGINE.newVm(_ -> {});
        var box = new SaveFixtures.CheckBox();
        vm.defineReadOnlyVariable("box", ScriptType.of(SaveFixtures.CheckBox.class), box);
        vm.loadAll(List.of(source("library", LIBRARY), source("keeper", """
                import library;
                box.put(fn(n) => library.spin(n) == n);
                """)));

        for (var run = 0; run < 3; run++) {
            assertThat(box.get().test(WORK)).isTrue();
        }
        var trap = catchThrowableOfType(ScriptTrap.class, () -> box.get().test(3 * WORK));

        assertThat(trap.kind()).isEqualTo(TrapKind.EXECUTION_BUDGET_EXCEEDED);
        assertThat(trap.limit()).isEqualTo(OptionalLong.of(BUDGET));
        assertThat(trap.budgetOwner()).isEmpty();
    }

    /// Each module's installation runs its initialiser on a share granted to that module, which a trap names when
    /// the budget runs out in another module's code (design TR2).
    @Test
    void eachModuleInitialiserGetsAShareOwnedByItsModule() {
        var output = new ArrayList<String>();
        var vm = ENGINE.newVm(output::add);
        vm.load(source("library", LIBRARY));
        for (var name : List.of("first", "second", "third")) {
            vm.load(source(name, "import library;\nprint(library.spin(400));"));
        }

        var trap = catchThrowableOfType(
                ScriptTrap.class, () -> vm.load(source("greedy", "import library;\nlet done = library.spin(1200);")));

        assertThat(output).containsExactly("400", "400", "400");
        assertThat(trap.kind()).isEqualTo(TrapKind.EXECUTION_BUDGET_EXCEEDED);
        assertThat(trap.moduleName()).isEqualTo("library");
        assertThat(trap.budgetOwner()).contains("greedy");
    }

    /// A host function that calls back into the VM during a call makes a nested entry, which spends the call's
    /// share: re-entering through Java cannot multiply a budget (design MT2).
    @Test
    void aNestedEntrySharesItsCallersShare() {
        var vm = ENGINE.newVm(_ -> {});
        vm.load(source("library", LIBRARY));
        var spin = vm.function("library", "spin", IntUnaryOperator.class);
        vm.defineFunction("host.again", IntSupplier.class, () -> spin.applyAsInt(WORK));
        vm.load(source("caller", """
                import library;
                export fn twice() -> i32 {
                    return host.again() + library.spin(400);
                }
                export fn thrice() -> i32 {
                    return host.again() + host.again() + library.spin(400);
                }
                """));

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.call("caller", "thrice"));

        assertThat(vm.call("caller", "twice")).isEqualTo(2 * WORK);
        assertThat(trap.kind()).isEqualTo(TrapKind.EXECUTION_BUDGET_EXCEEDED);
        assertThat(trap.moduleName()).isEqualTo("library");
        assertThat(trap.budgetOwner()).contains("caller");
    }

    /// The initialisers a restore runs, of the variables its modules add, run on a share per module, under the
    /// VM's limits: a loop there traps the restore as any initialiser's trap does (milestone 7 design 10.3)
    /// instead of running unbounded.
    @Test
    void aRestoreRunsEachAddedInitialiserOnAShareOfItsOwn() {
        var saved = ENGINE.newVm(_ -> {});
        saved.loadAll(List.of(source("first", "var n = 1;"), source("second", "var n = 2;")));
        var bytes = saved.save();
        var vm = ENGINE.newVm(_ -> {});
        var fitting = ENGINE.compileAll(
                List.of(
                        source("first", "var n = 1;\nvar w = " + loop(WORK)),
                        source("second", "var n = 2;\nvar w = " + loop(WORK))),
                vm.definitions());
        vm.restore(SavedVm.parse(bytes), fitting);
        var looping = ENGINE.newVm(_ -> {});
        var endless = ENGINE.compileAll(
                List.of(source("first", "var n = 1;\nvar w = " + loop(-1)), source("second", "var n = 2;")),
                looping.definitions());

        var trap = catchThrowableOfType(ScriptTrap.class, () -> looping.restore(SavedVm.parse(bytes), endless));

        assertThat(vm.evaluate("1")).isEqualTo(1);
        assertThat(trap.kind()).isEqualTo(TrapKind.EXECUTION_BUDGET_EXCEEDED);
        assertThat(trap.limit()).isEqualTo(OptionalLong.of(BUDGET));
    }

    /// A transaction is one call with one share, whatever its action calls (design MT3, TX1): its entry points,
    /// snippets, evaluations and Java callbacks share it, granted to no module, and the call after it gets a share
    /// of its own. The trap rolls the transaction back.
    @Test
    void aTransactionIsOneShare() {
        var vm = ENGINE.newVm(_ -> {});
        var box = new SaveFixtures.CheckBox();
        vm.defineReadOnlyVariable("box", ScriptType.of(SaveFixtures.CheckBox.class), box);
        vm.loadAll(List.of(source("library", LIBRARY), source("keeper", """
                import library;
                box.put(fn(n) => library.spin(n) == n);
                """)));
        var spin = vm.function("library", "spin", IntUnaryOperator.class);
        var snippet = vm.snippet("spin(400)", IntSupplier.class);
        var entries = List.<IntSupplier>of(
                () -> spin.applyAsInt(WORK),
                () -> (Integer) vm.call("library", "spin", WORK),
                snippet,
                () -> (Integer) vm.evaluate("spin(400)"),
                () -> box.get().test(WORK) ? WORK : 0);

        for (var first = 0; first < entries.size(); first++) {
            var once = entries.get(first);
            var twice = entries.get((first + 1) % entries.size());
            var thrice = entries.get((first + 2) % entries.size());
            var done = new int[1];
            vm.transaction(() -> done[0] = once.getAsInt() + twice.getAsInt());
            var trap = catchThrowableOfType(
                    ScriptTrap.class,
                    () -> vm.transaction(() -> {
                        done[0] = once.getAsInt() + twice.getAsInt() + thrice.getAsInt();
                    }));

            assertThat(done[0]).isEqualTo(2 * WORK);
            assertThat(trap.kind()).isEqualTo(TrapKind.EXECUTION_BUDGET_EXCEEDED);
            assertThat(trap.budgetOwner()).isEmpty();
            assertThat(spin.applyAsInt(WORK)).isEqualTo(WORK);
        }
    }

    /// Returns an initialiser expression whose loop runs `iterations` times, forever if negative.
    private static String loop(int iterations) {
        return """
                count(%d);
                fn count(n: i32) -> i32 {
                    var i = 0;
                    while n < 0 || i < n {
                        i += 1;
                    }
                    return i;
                }
                """.formatted(iterations);
    }

    private static Source source(String name, String text) {
        return Source.of(name + ".script", text);
    }
}
