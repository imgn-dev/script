package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.internal.runtime.VmInvariants;
import be.imgn.script.internal.runtime.VmInvariants.Slots;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import java.util.stream.Stream;
import org.assertj.core.api.AbstractThrowableAssert;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/// Milestone 7 design 5.13.9 and 5.13.10, B4: a restore or a reload runs the initialisers of the variables new to
/// the state with the restored state live, so that a function value or a subscription that state holds can run
/// code reading a variable whose initialiser has not run yet. Such a use fails the restore, which leaves the VM
/// unusable, or the reload, which is rolled back, with an `IllegalStateException` that says so: at the use itself,
/// whatever the variable's storage, the way the code reached it and what it would have done with the value; and,
/// behind that, a null dereferenced or copied into the state.
class UninitialisedReadTest {

    private static final String UNUSABLE = "this VM's restore failed; create a new VM";

    /// More top-level statements than one method of a module initialiser holds.
    private static final int LARGE_INITIALISER_STATEMENTS = 1_001;

    private static final Engine ENGINE = Engine.builder()
            .declareClass(SaveFixtures.Item.class)
            .declareClass(CallbackFixtures.Callback.class)
            .declareClass(CallbackFixtures.Keeper.class)
            .declareCodec("item", SaveFixtures.Item.class, new SaveFixtures.ItemCodec())
            .defineFunction("item", SaveFixtures.ItemSource.class, SaveFixtures.Item::new)
            .declareEvent("tick", ScriptType.I32)
            .build();

    /// The state both versions share: `cb`, armed by `arm` to call `show`, which only the new version reads
    /// new variables in; `count`, `kept` and `o.total`, which `show` also changes in place before its read. `arm`
    /// also gives `show` to `o`, whose `fire` calls it.
    private static final String COMMON = """
            fn noop() {}
            var cb: fn() = noop;
            var count = 1;
            var kept: List<i32> = [9];
            let s1 = events.tick.subscribe(fn(dt) => cb());
            export fn arm() { cb = show; o.setHook(show); }
            export fn setCb(f: fn()) { cb = f; }
            export fn state() -> string { return "${count} ${kept.length} ${kept[0]} ${o.total()}"; }
            """;

    private static final String OTHER = """
            o: var n = 1;
            fn nothing() {}
            var hook: fn() = nothing;
            export fn bump() { n = n + 10; }
            export fn total() -> i32 { return n; }
            export fn setHook(f: fn()) { hook = f; }
            export fn fire() { hook(); }
            """;

    private final List<String> printed = new ArrayList<>();

    /// What the host functions `note` received.
    private final List<Integer> noted = new ArrayList<>();

    /// `show`, run by `n2`'s initialiser through the restored `cb`, copies the new `fresh`, still null, into the
    /// kept `kept`: the copy fails, naming the variable copied, not the place it would have gone.
    @ParameterizedTest
    @EnumSource(Route.class)
    void aNewVariableCopiedIntoTheStateFails(Route route) {
        var outcome = run(route, """
                var n2 = init2();
                var fresh: List<i32> = [1, 2];
                fn init2() -> i32 { cb(); return 1; }
                fn show() { count = 42; kept.add(7); o.bump(); kept = fresh; }
                """);

        outcome.failure()
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("the initialiser of 'm.n2' used 'm.fresh' before its initialiser ran");
        outcome.checkFailed();
    }

    /// `show` dereferences the new `fresh`, still null: the read fails before any `NullPointerException`, never a
    /// raw exception to the host.
    @ParameterizedTest
    @EnumSource(Route.class)
    void aNullDereferencedThroughAFunctionValueFails(Route route) {
        var outcome = run(route, """
                var n2 = init2();
                var fresh: List<i32> = [1, 2];
                fn init2() -> i32 { cb(); return 1; }
                fn show() { count = 42; kept.add(7); o.bump(); print("${fresh.length}"); }
                """);

        outcome.failure()
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("the initialiser of 'm.n2' used 'm.fresh' before its initialiser ran");
        outcome.checkFailed();
    }

    /// The initialiser raises `tick`: a reload keeps `s1` in its registry meanwhile (S1), so `s1` calls `show`,
    /// whose read fails through the event's Java boundary, which does not catch it. A restore lists `s1` only after
    /// its module's initialisers, so the raise reaches nothing.
    @ParameterizedTest
    @EnumSource(Route.class)
    void aNullDereferencedThroughARaiseFails(Route route) {
        var outcome = run(route, """
                var n2 = init2();
                var fresh: List<i32> = [1, 2];
                fn init2() -> i32 { events.tick.raise(1); return 1; }
                fn show() { count = 42; kept.add(7); o.bump(); print("${fresh.length}"); }
                """);

        if (route == Route.RESTORE) {
            assertThatCode(outcome.action()).doesNotThrowAnyException();
            assertThat(outcome.vm().call("m", "state")).isEqualTo("1 1 9 1");
            return;
        }
        outcome.failure()
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("the initialiser of 'm.n2' used 'm.fresh' before its initialiser ran");
        outcome.checkFailed();
    }

    /// The new sum-type variable `shape` holds no variant yet: its tag selects `Dots`, whose list is null.
    @ParameterizedTest
    @EnumSource(Route.class)
    void aSumTypeVariableReadBeforeItsInitialiserFails(Route route) {
        var outcome = run(route, """
                enum Shape { Dots(List<i32>), Empty }
                var keptShape: Shape = Shape.Empty;
                var n2 = init2();
                var shape: Shape = Shape.Dots([1]);
                fn init2() -> i32 { cb(); return 1; }
                fn show() { count = 42; keptShape = shape; }
                """);

        outcome.failure()
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("the initialiser of 'm.n2' used 'm.shape' before its initialiser ran");
        outcome.checkFailed();
    }

    /// The new variable `thing`, of the non-null Java type `Item`, holds null before its initialiser runs.
    @ParameterizedTest
    @EnumSource(Route.class)
    void aJavaTypedVariableReadBeforeItsInitialiserFails(Route route) {
        var outcome = run(route, """
                var things: List<Item> = [];
                var n2 = init2();
                var thing: Item = item(3);
                fn init2() -> i32 { cb(); return 1; }
                fn show() { count = 42; things.add(thing); }
                """);

        outcome.failure()
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("the initialiser of 'm.n2' used 'm.thing' before its initialiser ran");
        outcome.checkFailed();
    }

    /// The cases of the table of plan amendment 144: every kind of storage a new variable has, reached before its
    /// initialiser in every way phase 3 can reach it, on both routes.
    static Stream<Arguments> uses() {
        var cases = new ArrayList<Arguments>();
        for (var reach : Reach.values()) {
            for (var kind : Kind.values()) {
                if (reach.appliesTo(kind)) {
                    for (var route : Route.values()) {
                        cases.add(Arguments.of(reach, kind, route));
                    }
                }
            }
        }
        return cases.stream();
    }

    /// Code that phase 3 runs uses a new variable before its initialiser ran: the use itself fails the restore or
    /// the reload, naming the variable and the initialiser that was running, whatever the variable's storage
    /// (scalars that would read as `0`, `false` or `""` included) and whatever the code would have done with the
    /// value (compute from it, copy it, hand it to Java, or write it): no value reaches the host function `note`.
    @ParameterizedTest(name = "{0}, {1}, {2}")
    @MethodSource("uses")
    void aUseOfANewVariableBeforeItsInitialiserFailsAtTheUse(Reach reach, Kind kind, Route route) {
        var outcome = run(route, reach.scenario(kind));

        if (route == Route.RESTORE && reach == Reach.RAISE) {
            // A restore lists the subscriptions of `m` once its initialisers ran: the raise reaches nothing.
            assertThatCode(outcome.action()).doesNotThrowAnyException();
            assertThat(outcome.vm().call("m", "state")).isEqualTo("1 1 9 1");
            return;
        }
        if (route == Route.RELOAD && (reach == Reach.SNIPPET || reach == Reach.GLOBAL_VARIABLE)) {
            // A reload publishes `fresh` once its module's initialisers ran, as an installation does: the host
            // finds no such path, and the initialiser traps.
            outcome.failure().isInstanceOf(ScriptTrap.class);
            outcome.checkFailed();
            return;
        }
        outcome.failure().isInstanceOf(IllegalStateException.class).hasMessage(reach.message());
        assertThat(noted).isEmpty();
        outcome.checkFailed();
    }

    /// A variable the migration resets runs its initialiser in phase 3 too, and is not initialised before.
    @ParameterizedTest
    @EnumSource(Route.class)
    void aResetVariableUsedBeforeItsInitialiserFails(Route route) {
        var before = "m: import o;\n" + COMMON + "var level: i32 = 4;\nfn show() {}";
        var after = "m: import o;\n" + COMMON + """
                var n2 = init2();
                var level: f32 = 2.5;
                fn init2() -> i32 { cb(); return 1; }
                fn show() { count = i32(level); }
                """;
        Migration reset =
                mismatch -> mismatch instanceof Mismatch.VariableTypeChanged ? Resolution.reset() : Resolution.accept();
        var outcome = run(
                route,
                new Scenario(
                        List.of(OTHER, before), List.of("m.arm"), List.of(OTHER, after), List.of("m"), "0", reset));

        outcome.failure()
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("the initialiser of 'm.n2' used 'm.level' before its initialiser ran");
        outcome.checkFailed();
    }

    /// The uses that come after a variable's initialiser ran are not failures: a new module's top-level code, its
    /// functions and the state's code reading its variables once each is declared, and a new variable's
    /// initialiser reading the variables initialised before it, through the state's code too.
    @ParameterizedTest
    @EnumSource(Route.class)
    void usesAfterTheInitialisersRanSucceed(Route route) {
        var module = """
                n: import o;
                export var first = 3;
                var second = first + twice();
                fn twice() -> i32 { return first * 2; }
                var third = fire();
                fn fire() -> i32 { o.fire(); return second; }
                print("${first} ${second} ${third}");
                export fn sum() -> i32 { return first + second + third; }
                """;
        var after = "m: import o;\nimport n;\n" + COMMON + """
                var n2 = init2();
                var fresh = n2 + 1;
                var later = init3();
                fn init2() -> i32 { return n.first; }
                fn init3() -> i32 { cb(); return fresh; }
                fn show() { count = n.first; }
                export fn total() -> i32 { return n.sum() + n2 + fresh + later + count; }
                """;
        var outcome = run(
                route,
                new Scenario(
                        List.of(OTHER, "m: import o;\n" + COMMON + "fn show() {}"),
                        List.of("m.arm"),
                        List.of(OTHER, module, after),
                        List.of("n", "m"),
                        "0",
                        _ -> Resolution.accept()));

        assertThatCode(outcome.action()).doesNotThrowAnyException();
        assertThat(printed).endsWith("3 9 9");
        // n: 3 + 9 + 9; m: n2 3, fresh 4, later 4, count 3 (set by `show` through `cb`).
        assertThat(outcome.vm().call("m", "total")).isEqualTo(21 + 3 + 4 + 4 + 3);
        VmInvariants.check(outcome.vm());
    }

    /// The same uses as [#aUseOfANewVariableBeforeItsInitialiserFailsAtTheUse], once the variable's initialiser
    /// ran, succeed and see its value, whatever its storage: on the route that runs the initialisers of the new
    /// variables one by one, and on the one that runs the whole initialiser of a new module, whose declaration
    /// makes the variable usable.
    @ParameterizedTest(name = "{0}, {1}, whole module: {2}")
    @MethodSource("usesOnceInitialised")
    void aUseOfANewVariableOnceItsInitialiserRanSucceeds(Kind kind, Route route, boolean wholeModule) {
        var shared = "m: import o;\n" + COMMON + kind.fill(kind.declarations + "var keptCopy: {T} = {V};\n");
        Scenario scenario;
        if (wholeModule) {
            var module = "n: import o;\n" + kind.fill(kind.declarations + """
                    export var fresh: {T} = {V};
                    var a = init();
                    fn init() -> i32 { o.fire(); return 1; }
                    export fn digest(v: {T}) -> i32 { return {Uv}; }
                    """);
            var after = shared.replace("m: import o;\n", "m: import o;\nimport n;\n")
                    + "fn show() { count = n.digest(n.fresh); }\n";
            scenario = new Scenario(
                    List.of(OTHER, shared + "fn show() {}\n"),
                    List.of("m.arm"),
                    List.of(OTHER, module, after),
                    List.of("n", "m"),
                    "0",
                    _ -> Resolution.accept());
        } else {
            var after = shared + kind.fill("""
                    var fresh: {T} = {V};
                    var n2 = init2();
                    fn init2() -> i32 { cb(); return 1; }
                    fn show() { count = {U}; keptCopy = fresh; }
                    """);
            scenario = new Scenario(
                    List.of(OTHER, shared + "fn show() {}\n"),
                    List.of("m.arm"),
                    List.of(OTHER, after),
                    List.of("m"),
                    "0",
                    _ -> Resolution.accept());
        }
        var outcome = run(route, scenario);

        assertThatCode(outcome.action()).doesNotThrowAnyException();
        var expected = switch (kind) {
            case I32 -> 10;
            case F32, VECTOR, NULLABLE_STRING, TAG -> 2;
            case STRING, STRUCT -> 3;
            case OPTION -> 4;
            case BOOL, LIST, FUNCTION, JAVA -> 1;
        };
        assertThat(outcome.vm().call("m", "state")).isEqualTo(expected + " 1 9 1");
        VmInvariants.check(outcome.vm());
    }

    static Stream<Arguments> usesOnceInitialised() {
        var cases = new ArrayList<Arguments>();
        for (var kind : Kind.values()) {
            for (var route : Route.values()) {
                cases.add(Arguments.of(kind, route, false));
                cases.add(Arguments.of(kind, route, true));
            }
        }
        return cases.stream();
    }

    /// A large module initialiser is split into parts: a declaration in a later part makes its variable usable
    /// too, and a use before it still fails.
    @ParameterizedTest
    @EnumSource(Route.class)
    void aSplitModuleInitialiserDeclaresItsVariablesInItsParts(Route route) {
        var statements = "nothing();\n".repeat(LARGE_INITIALISER_STATEMENTS);
        var module = "n: import o;\nfn nothing() {}\n" + statements + """
                var early = init();
                export var fresh = 3;
                var late = init();
                fn init() -> i32 { o.fire(); return 1; }
                export fn read() -> i32 { return fresh; }
                """;
        var shared = "m: import o;\n" + COMMON;
        var after = shared.replace("m: import o;\n", "m: import o;\nimport n;\n") + "fn show() { count = n.read(); }\n";
        var outcome = run(
                route,
                new Scenario(
                        List.of(OTHER, shared + "fn show() {}\n"),
                        List.of("m.arm"),
                        List.of(OTHER, module, after),
                        List.of("n", "m"),
                        "0",
                        _ -> Resolution.accept()));

        outcome.failure()
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("the initialiser of module 'n' used 'n.fresh' before its initialiser ran");
        outcome.checkFailed();

        var fine = run(
                route,
                new Scenario(
                        List.of(OTHER, shared + "fn show() {}\n"),
                        List.of("m.arm"),
                        List.of(OTHER, module.replace("var early = init();\n", ""), after),
                        List.of("n", "m"),
                        "0",
                        _ -> Resolution.accept()));
        assertThatCode(fine.action()).doesNotThrowAnyException();
        assertThat(fine.vm().call("m", "state")).isEqualTo("3 1 9 1");
    }

    /// A snippet a host function compiles while phase 3 runs names the publications of the modules restored or
    /// kept, as at any time: its read of one that is initialised sees the value. (A waiting one fails at the
    /// read, or is not defined yet on a reload: [#aUseOfANewVariableBeforeItsInitialiserFailsAtTheUse].)
    @ParameterizedTest
    @EnumSource(Route.class)
    void aSnippetDuringPhaseThreeReadsAnInitialisedPublication(Route route) {
        var published = "p: export global var known = 6;\nexport fn bump() { known = known + 1; }";
        var after = "m: import o;\n" + COMMON + """
                var n2 = init2();
                fn init2() -> i32 { return peek(); }
                fn show() {}
                export fn second() -> i32 { return n2; }
                """;
        var outcome = run(
                route,
                new Scenario(
                        List.of(OTHER, published, "m: import o;\n" + COMMON + "fn show() {}"),
                        List.of("m.arm", "p.bump"),
                        List.of(OTHER, published, after),
                        List.of("m"),
                        "known * 2",
                        _ -> Resolution.accept()));

        assertThatCode(outcome.action()).doesNotThrowAnyException();
        assertThat(outcome.vm().call("m", "second")).isEqualTo(14);
        VmInvariants.check(outcome.vm());
    }

    /// A variable whose module did not change resets when a type of another module it holds changes (here from a
    /// struct to an enum): the module is reloaded with the other, as an importer of a changed definition must
    /// be, and its new classes, like a restore's, have used nothing before phase 3. Code of the module that
    /// changed reaches the variable before its initialiser: the use fails.
    @ParameterizedTest
    @EnumSource(Route.class)
    void aResetVariableOfAnUnchangedModuleUsedBeforeItsInitialiserFails(Route route) {
        var aBefore = """
                a: export struct W { x: i32 }
                fn nothing() {}
                var hook: fn() = nothing;
                export fn make() -> W { return W { x: 1 }; }
                export fn touch(v: W) -> i32 { return 1; }
                export fn setHook(f: fn()) { hook = f; }
                """;
        var aAfter = """
                a: export enum W { One, Two }
                fn nothing() {}
                var hook: fn() = nothing;
                var n2 = init2();
                fn init2() -> i32 { hook(); return 1; }
                export fn make() -> W { return W.Two; }
                export fn touch(v: W) -> i32 { return 2; }
                export fn setHook(f: fn()) { hook = f; }
                """;
        var m = "m: import o;\nimport a;\n" + COMMON + """
                var w: a.W = a.make();
                export fn armA() { a.setHook(show); }
                fn show() { count = a.touch(w); }
                """;
        Migration reset =
                mismatch -> mismatch instanceof Mismatch.VariableTypeChanged ? Resolution.reset() : Resolution.accept();
        var scenario = new Scenario(
                List.of(OTHER, aBefore, m),
                List.of("m.arm", "m.armA"),
                List.of(OTHER, aAfter, m),
                List.of("a", "m"),
                "0",
                reset);
        if (route == Route.RELOAD) {
            var alone = newVm(scenario);
            alone.loadAll(sourcesOf(scenario.before()));
            assertThatThrownBy(() -> alone.reload(List.of(source(aAfter)), reset))
                    .isInstanceOf(DefinitionsChangedException.class);
        }

        var outcome = run(route, scenario);

        outcome.failure()
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("the initialiser of 'a.n2' used 'm.w' before its initialiser ran");
        outcome.checkFailed();
    }

    /// A lambda the state holds is bound to the new version of its code, which uses the variable for the first
    /// time: a variable the migration resets, read by a lambda whose body did not change, or a new variable, read
    /// by one whose body did. Each lambda sets `count` to 1 in version 1, as `checkFailed` expects of a raise.
    @ParameterizedTest(name = "{0}, reset: {1}")
    @MethodSource("routesTwice")
    void aKeptLambdaUsingAVariableBeforeItsInitialiserFails(Route route, boolean reset) {
        var before = "m: import o;\n" + COMMON + """
                var level: i32 = 4;
                fn setCount(v: i32) { count = v; }
                export fn armLambda() { cb = fn() => setCount(LAMBDA); }
                fn show() {}
                """.replace("LAMBDA", reset ? "i32(level) - 3" : "1");
        var after = "m: import o;\n" + COMMON
                + """
                var n2 = init2();
                var level: LEVEL;
                var fresh = 3;
                fn init2() -> i32 { cb(); return 1; }
                fn setCount(v: i32) { count = v; }
                export fn armLambda() { cb = fn() => setCount(LAMBDA); }
                fn show() {}
                """.replace("LEVEL", reset ? "f32 = 2.5" : "i32 = 4")
                        .replace("LAMBDA", reset ? "i32(level) - 3" : "fresh");
        Migration migration =
                mismatch -> mismatch instanceof Mismatch.VariableTypeChanged ? Resolution.reset() : Resolution.accept();
        var outcome = run(
                route,
                new Scenario(
                        List.of(OTHER, before),
                        List.of("m.armLambda"),
                        List.of(OTHER, after),
                        List.of("m"),
                        "0",
                        migration));

        outcome.failure()
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("the initialiser of 'm.n2' used '" + (reset ? "m.level" : "m.fresh")
                        + "' before its initialiser ran");
        outcome.checkFailed();
    }

    static Stream<Arguments> routesTwice() {
        var cases = new ArrayList<Arguments>();
        for (var route : Route.values()) {
            cases.add(Arguments.of(route, true));
            cases.add(Arguments.of(route, false));
        }
        return cases.stream();
    }

    /// A reload withdraws the publications of a module it replaces while that module's initialisers run, as an
    /// installation publishes only once they returned: a snippet compiled before the reload, whose class read the
    /// published variable then, compiles again and does not find it, and a host's handle on it is retired. Neither
    /// reads the variable before its initialiser.
    @Test
    void aSnippetOrAHandleTakenBeforeAReloadDoesNotReadAVariableItsModuleResets() {
        var vm = ENGINE.newVm(printed::add);
        var cached = new IntSupplier[1];
        var handle = new GlobalVariable[1];
        vm.defineFunction("peekCached", IntSupplier.class, () -> cached[0].getAsInt());
        vm.defineFunction("peekHandle", IntSupplier.class, () -> handle[0].getInt());
        vm.load(source("m: export global var level: i32 = 4;"));
        cached[0] = vm.snippet("level * 2", IntSupplier.class);
        assertThat(cached[0].getAsInt()).isEqualTo(8);
        handle[0] = vm.variable("level");
        Migration reset =
                mismatch -> mismatch instanceof Mismatch.VariableTypeChanged ? Resolution.reset() : Resolution.accept();

        for (var peek : List.of("peekCached", "peekHandle")) {
            var version2 = source("m: var n2 = init2();\nexport global var level: f32 = 2.5;\n"
                    + "fn init2() -> i32 { return PEEK(); }".replace("PEEK", peek));
            assertThatThrownBy(() -> vm.reload(List.of(version2), reset))
                    .isInstanceOf(ScriptTrap.class)
                    .rootCause()
                    .satisfiesAnyOf(
                            cause -> assertThat(cause)
                                    .isInstanceOf(CompilationException.class)
                                    .hasMessageContaining("unknown name 'level'"),
                            cause -> assertThat(cause)
                                    .isInstanceOf(IllegalStateException.class)
                                    .hasMessage("the definition of global variable 'level' was retired by a reload"));
        }
        assertThat(cached[0].getAsInt()).isEqualTo(8);
        assertThat(handle[0].getInt()).isEqualTo(4);
    }

    /// A restore whose migration failed leaves the VM unchanged and restorable: the second restore's classes are
    /// new, and a use before an initialiser fails at the use.
    @Test
    void aSecondRestoreAfterAFailedMigrationFailsAUseAtTheUse() {
        var before = "m: import o;\n" + COMMON + "var level: i32 = 4;\nfn show() {}";
        var after = "m: import o;\n" + COMMON + """
                var n2 = init2();
                var level: f32 = 2.5;
                fn init2() -> i32 { cb(); return 1; }
                fn show() { count = i32(level); }
                """;
        var scenario = new Scenario(
                List.of(OTHER, before),
                List.of("m.arm"),
                List.of(OTHER, after),
                List.of("m"),
                "0",
                _ -> Resolution.accept());
        var saved = newVm(scenario);
        saved.loadAll(sourcesOf(scenario.before()));
        saved.call("m", "arm");
        var save = SavedVm.parse(saved.save());
        var vm = newVm(scenario);
        var modules = ENGINE.compileAll(sourcesOf(scenario.after()), vm.definitions());

        assertThatThrownBy(() -> vm.restore(save, modules, _ -> Resolution.fail()))
                .isInstanceOf(StateMismatchException.class);
        assertThatThrownBy(() -> vm.restore(
                        save,
                        modules,
                        mismatch -> mismatch instanceof Mismatch.VariableTypeChanged
                                ? Resolution.reset()
                                : Resolution.accept()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("the initialiser of 'm.n2' used 'm.level' before its initialiser ran");
        assertThatThrownBy(() -> vm.call("m", "state")).hasMessage(UNUSABLE);
    }

    /// A module the state lost, by a restore that dropped it, and that comes back under the same name is new to
    /// the state: its classes are new, and its whole initialiser runs.
    @ParameterizedTest
    @EnumSource(Route.class)
    void aModuleDroppedAndAddedBackFailsAUseAtTheUse(Route route) {
        var n = "n: import o;\nvar a = init();\nexport var fresh = 5;\nfn init() -> i32 { o.fire(); return 1; }";
        var mWithN = "m: import o;\nimport n;\n" + COMMON + "fn show() { count = n.fresh; }";
        var mAlone = "m: import o;\n" + COMMON + "fn show() {}";
        // The VM that had `n`, saved, then restored without it.
        var first = newVm(new Scenario(List.of(), List.of(), List.of(), List.of(), "0", _ -> Resolution.accept()));
        first.loadAll(sourcesOf(List.of(OTHER, "n: export var fresh = 5;", mWithN)));
        first.call("m", "arm");
        var dropped = newVm(new Scenario(List.of(), List.of(), List.of(), List.of(), "0", _ -> Resolution.accept()));
        dropped.restore(
                SavedVm.parse(first.save()),
                ENGINE.compileAll(sourcesOf(List.of(OTHER, mAlone)), dropped.definitions()),
                mismatch -> mismatch instanceof Mismatch.ModuleMissing ? Resolution.drop() : Resolution.accept());
        var current = sourcesOf(List.of(OTHER, n, mWithN));
        ThrowingCallable action;
        Vm target;
        if (route == Route.RELOAD) {
            target = dropped;
            action = () -> dropped.reload(current.subList(1, 3));
        } else {
            var save = SavedVm.parse(dropped.save());
            var restored =
                    newVm(new Scenario(List.of(), List.of(), List.of(), List.of(), "0", _ -> Resolution.accept()));
            target = restored;
            action = () -> restored.restore(save, ENGINE.compileAll(current, restored.definitions()));
        }

        assertThatThrownBy(action)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("the initialiser of module 'n' used 'n.fresh' before its initialiser ran");
        if (route == Route.RELOAD) {
            assertThat(target.call("m", "state")).isEqualTo("1 1 9 1");
        } else {
            assertThatThrownBy(() -> target.call("m", "state")).hasMessage(UNUSABLE);
        }
    }

    /// Runs version 1 of `m` with `o`, arms `cb`, then brings the state to version 2, `COMMON` with `added`, by
    /// `route`.
    private Outcome run(Route route, String added) {
        return run(
                route,
                new Scenario(
                        List.of(OTHER, "m: import o;\n" + COMMON + "fn show() {}"),
                        List.of("m.arm"),
                        List.of(OTHER, "m: import o;\n" + COMMON + added),
                        List.of("m"),
                        "0",
                        _ -> Resolution.accept()));
    }

    /// Loads `scenario`'s first version, makes its set-up calls, then brings the state to its second version by
    /// `route`.
    private Outcome run(Route route, Scenario scenario) {
        var vm = newVm(scenario);
        vm.loadAll(sourcesOf(scenario.before()));
        for (var call : scenario.setUp()) {
            var dot = call.indexOf('.');
            vm.call(call.substring(0, dot), call.substring(dot + 1));
        }
        var save = HexFormat.of().formatHex(vm.save());
        var slots = VmInvariants.slotsOf(vm);
        var current = sourcesOf(scenario.after());
        if (route == Route.RELOAD) {
            var reloaded = current.stream()
                    .filter(source -> scenario.reloaded().contains(moduleNameOf(source)))
                    .toList();
            return new Outcome(route, vm, save, slots, () -> vm.reload(reloaded, scenario.migration()));
        }
        var restored = newVm(scenario);
        return new Outcome(
                route,
                restored,
                save,
                slots,
                () -> restored.restore(
                        SavedVm.parse(HexFormat.of().parseHex(save)),
                        ENGINE.compileAll(current, restored.definitions()),
                        scenario.migration()));
    }

    /// Returns a VM of the engine with the host functions the scenarios call: `note` keeps an `i32`, `peek` runs
    /// `scenario`'s snippet, and `readFresh` reads the global variable `fresh` through a handle.
    private Vm newVm(Scenario scenario) {
        var vm = ENGINE.newVm(printed::add);
        vm.defineFunction("note", IntConsumer.class, noted::add);
        vm.defineFunction(
                "peek",
                IntSupplier.class,
                () -> vm.snippet(scenario.snippet(), IntSupplier.class).getAsInt());
        vm.defineFunction(
                "readFresh",
                IntSupplier.class,
                () -> String.valueOf(vm.variable("fresh").get()).length());
        return vm;
    }

    private static List<Source> sourcesOf(List<String> modules) {
        return modules.stream().map(UninitialisedReadTest::source).toList();
    }

    private static Source source(String module) {
        var colon = module.indexOf(':');
        return Source.of(module.substring(0, colon) + ".script", module.substring(colon + 1));
    }

    private static String moduleNameOf(Source source) {
        return source.name().substring(0, source.name().indexOf('.'));
    }

    /// How the state meets version 2.
    enum Route {
        /// The VM of version 1 is saved, and its save restored into a new VM.
        RESTORE,
        /// Version 2 is reloaded into the VM of version 1.
        RELOAD
    }

    /// The storage of a new variable `fresh`: its declarations, type and initial value, and an expression of type
    /// `i32` that uses a value `{v}` of it without dereferencing it, so that a `null` or a scalar's JVM default
    /// would go on unnoticed. Each kind says whether the host can read a global variable of it, and whether a
    /// snippet can name its type.
    enum Kind {
        I32("", "i32", "5", "{v} * 2", true, true),
        F32("", "f32", "2.5", "i32({v})", true, true),
        BOOL("", "bool", "true", "if {v} { 1 } else { 2 }", true, true),
        STRING("", "string", "\"abc\"", "{v}.length", true, true),
        NULLABLE_STRING("", "string?", "\"abc\"", "if {v} == null { 1 } else { 2 }", true, true),
        TAG(
                "export enum Mode { Off, On }\n",
                "Mode",
                "Mode.On",
                "match {v} { Mode.Off => 1, Mode.On => 2 }",
                false,
                false),
        STRUCT("export struct Pair { a: i32, b: f32 }\n", "Pair", "Pair { a: 3, b: 1.5 }", "{v}.a", false, false),
        VECTOR("", "vec3", "vec3(1.0, 2.0, 3.0)", "i32({v}.y)", false, true),
        OPTION("", "Option<i32>", "Some(4)", "match {v} { Some(n) => n, None => -1 }", false, true),
        LIST("", "List<i32>", "[1, 2]", "match Some({v}) { Some(_) => 1, None => 0 }", false, true),
        FUNCTION("", "fn() -> i32", "fn() => 3", "match Some({v}) { Some(_) => 1, None => 0 }", false, true),
        JAVA("", "Item", "item(3)", "match Some({v}) { Some(_) => 1, None => 0 }", true, true);

        private final String declarations;
        private final String type;
        private final String value;
        private final String use;
        private final boolean hostReadable;
        private final boolean snippetUsable;

        Kind(String declarations, String type, String value, String use, boolean hostReadable, boolean snippetUsable) {
            this.declarations = declarations;
            this.type = type;
            this.value = value;
            this.use = use;
            this.hostReadable = hostReadable;
            this.snippetUsable = snippetUsable;
        }

        /// Returns `text` with `{T}` replaced by the type, `{V}` by the initial value and `{U}` by the use of
        /// `fresh`, `{Ux}` by the use of `x`.
        String fill(String text) {
            return text.replace("{T}", type)
                    .replace("{V}", value)
                    .replace("{U}", use.replace("{v}", "fresh"))
                    .replace("{Uv}", use.replace("{v}", "v"));
        }
    }

    /// How code that phase 3 runs reaches `fresh` before its initialiser ran, and what it does with it.
    enum Reach {
        /// `n2`'s initialiser calls the restored `cb`, whose `show` computes from `fresh`.
        FUNCTION_VALUE("""
                var n2 = init2();
                var fresh: {T} = {V};
                fn init2() -> i32 { cb(); return 1; }
                fn show() { count = {U}; }
                """),
        /// `fresh`'s own initialiser calls `cb`, whose `show` reads `fresh`.
        OWN_INITIALISER("""
                var fresh: {T} = initFresh();
                fn initFresh() -> {T} { cb(); return {V}; }
                fn show() { count = {U}; }
                """),
        /// `n2`'s initialiser raises `tick`, which reaches the kept subscription `s1` on a reload.
        RAISE("""
                var n2 = init2();
                var fresh: {T} = {V};
                fn init2() -> i32 { events.tick.raise(1); return 1; }
                fn show() { count = {U}; }
                """),
        /// `n2`'s initialiser hands `cb` to Java, which calls it back.
        HOST_CALLBACK("""
                var n2 = init2();
                var fresh: {T} = {V};
                fn init2() -> i32 { Keeper.runNow(cb); return 1; }
                fn show() { count = {U}; }
                """),
        /// `show` hands what it computed from `fresh` to the host function `note`.
        HOST_NOTE("""
                var n2 = init2();
                var fresh: {T} = {V};
                fn init2() -> i32 { cb(); return 1; }
                fn show() { note({U}); count = 42; }
                """),
        /// `show` copies `fresh` into the kept `keptCopy`.
        COPY("""
                var n2 = init2();
                var fresh: {T} = {V};
                fn init2() -> i32 { cb(); return 1; }
                fn show() { keptCopy = fresh; count = 42; }
                """),
        /// `show` writes `fresh`, which its initialiser then writes again.
        WRITE("""
                var n2 = init2();
                var fresh: {T} = {V};
                fn init2() -> i32 { cb(); return 1; }
                fn show() { fresh = {V}; count = 42; }
                """),
        /// `cb` holds a function of `p`, which imports `m` and reads its exported `fresh`.
        IMPORTER(""),
        /// `n` is new to the state: its whole initialiser runs, and calls `o.fire`, whose hook, `m.show`, reads
        /// `n.fresh`, declared later.
        WHOLE_MODULE("""
                var a = init();
                export var fresh: {T} = {V};
                fn init() -> i32 { o.fire(); return 1; }
                """),
        /// `n` is new to the state: the initialiser of its `fresh` calls `o.fire`, whose hook, `m.show`, reads
        /// `n.fresh`.
        WHOLE_MODULE_OWN("""
                export var fresh: {T} = init();
                fn init() -> {T} { o.fire(); return {V}; }
                """),
        /// `n2`'s initialiser calls the host function `peek`, which runs a snippet that reads the published `fresh`.
        SNIPPET("""
                var n2 = init2();
                export global var fresh: {T} = {V};
                fn init2() -> i32 { return peek(); }
                fn show() {}
                """),
        /// `n2`'s initialiser calls the host function `readFresh`, which reads the published `fresh` through a
        /// [GlobalVariable].
        GLOBAL_VARIABLE("""
                var n2 = init2();
                export global var fresh: {T} = {V};
                fn init2() -> i32 { return readFresh(); }
                fn show() {}
                """);

        private final String added;

        Reach(String added) {
            this.added = added;
        }

        boolean appliesTo(Kind kind) {
            return switch (this) {
                case SNIPPET -> kind.snippetUsable;
                case GLOBAL_VARIABLE -> kind.hostReadable;
                default -> true;
            };
        }

        /// Returns the failure's message.
        String message() {
            return switch (this) {
                case OWN_INITIALISER -> "the initialiser of 'm.fresh' used 'm.fresh' before its initialiser ran";
                case WHOLE_MODULE, WHOLE_MODULE_OWN ->
                    "the initialiser of module 'n' used 'n.fresh' before its initialiser ran";
                default -> "the initialiser of 'm.n2' used 'm.fresh' before its initialiser ran";
            };
        }

        /// Returns the scenario of this reach for `kind`: version 1 has `kind`'s declarations and a kept
        /// `keptCopy` of its type.
        Scenario scenario(Kind kind) {
            var shared = "m: import o;\n" + COMMON + kind.fill(kind.declarations + "var keptCopy: {T} = {V};\n");
            var before = new ArrayList<>(List.of(OTHER, shared + "fn show() {}\n"));
            var setUp = new ArrayList<>(List.of("m.arm"));
            var after = new ArrayList<>(List.of(OTHER));
            var reloaded = new ArrayList<>(List.of("m"));
            switch (this) {
                case IMPORTER -> {
                    var arm = "export fn armPeek() { m.setCb(peek); }\n";
                    before.add("p: import m;\nfn peek() {}\n" + arm);
                    setUp.add("p.armPeek");
                    after.add(shared + kind.fill("""
                            var n2 = init2();
                            export var fresh: {T} = {V};
                            fn init2() -> i32 { cb(); return 1; }
                            export fn record(v: {T}) { count = {Uv}; }
                            fn show() {}
                            """));
                    after.add("p: import m;\nfn peek() { m.record(m.fresh); }\n" + arm);
                    reloaded.add("p");
                }
                case WHOLE_MODULE, WHOLE_MODULE_OWN -> {
                    after.add("n: import o;\n"
                            + kind.fill(
                                    kind.declarations + added + "export fn digest(v: {T}) -> i32 { return {Uv}; }\n"));
                    after.add(shared.replace("m: import o;\n", "m: import o;\nimport n;\n")
                            + "fn show() { count = n.digest(n.fresh); }\n");
                    reloaded.addFirst("n");
                }
                default -> after.add(shared + kind.fill(added));
            }
            return new Scenario(
                    before, setUp, after, reloaded, kind.use.replace("{v}", "fresh"), _ -> Resolution.accept());
        }
    }

    /// A first version of some modules, the calls that set its state up, and a second version.
    ///
    /// @param before the first version's modules, each `name: code`
    /// @param setUp the exported functions called once the first version is loaded, each `module.function`
    /// @param after the second version's modules
    /// @param reloaded the modules a reload reloads, among `after`
    /// @param snippet the text of the snippet the host function `peek` runs
    /// @param migration how a restore answers mismatches
    record Scenario(
            List<String> before,
            List<String> setUp,
            List<String> after,
            List<String> reloaded,
            String snippet,
            Migration migration) {}

    /// A restore or a reload to run.
    ///
    /// @param route how the state meets version 2
    /// @param vm the VM restored into, or reloaded
    /// @param save the save of version 1's VM, in hexadecimal
    /// @param slots the slots of version 1's VM
    /// @param action the restore or the reload
    private record Outcome(Route route, Vm vm, String save, Slots slots, ThrowingCallable action) {

        AbstractThrowableAssert<?, ? extends Throwable> failure() {
            return assertThatThrownBy(action);
        }

        /// Checks the VM after the failure: a restored VM is unusable; a reloaded one is as it was, version 1
        /// running on version 1's state, whatever `show` changed before the read.
        void checkFailed() {
            if (route == Route.RESTORE) {
                assertThatThrownBy(() -> vm.call("m", "state"))
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessage(UNUSABLE);
                return;
            }
            VmInvariants.checkAfterReload(vm, slots);
            assertThat(HexFormat.of().formatHex(vm.save())).isEqualTo(save);
            assertThat(vm.call("m", "state")).isEqualTo("1 1 9 1");
            vm.raise("tick", 1);
            assertThat(vm.call("m", "state")).isEqualTo("1 1 9 1");
        }
    }
}
