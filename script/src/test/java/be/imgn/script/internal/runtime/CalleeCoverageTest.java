package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.CallbackFixtures;
import be.imgn.script.Engine;
import be.imgn.script.Source;
import be.imgn.script.internal.ApiAccess;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/// Table 2 of milestone 6 design 13: a call through a function value read from each kind of place (F6's callee,
/// the call's first operand) × the effects that can replace the place's value during the call: a later
/// argument, the callee's own body, a callback from Java that the body calls (design 5), and a handler of an
/// event the body raises (design 9.5). Each row runs
/// twice: with the named, immortal value of `hit` in the module variable `g`, and with a mortal value doing the
/// same, a lambda whose captured list gives the three.
/// The place of another module's variable is read through its module, and changed through that module's
/// functions.
/// Places that need a protection hold the only reference to the value when the call starts, so that a missing
/// protection releases the callee while it runs, which the counts or the released value's poisoning catch; A
/// scoped parameter (milestone 6 design F11) holds a scoped lambda, written as the argument, which nothing can
/// replace: its arena entry covers the whole call. /// [VmInvariants#check] runs after each row, and the borrow
/// checker is on.
class CalleeCoverageTest {

    /// The module every row runs in: `hit`, and the lambdas `hitting` makes, add three after running the row's
    /// body effect, and `run` sets up the place, calls through it, and prints the call's result and the place's
    /// value afterwards; `@G@` is `hit` or such a lambda.
    private static final String PROGRAM = """
            import owner;
            fn addTen(x: i32) -> i32 { return x + 10; }
            fn hit(x: i32) -> i32 { @BODY@ return x + 3; }
            fn hitting(items: List<i32>) -> fn(i32) -> i32 {
                return fn(x: i32) -> i32 { @BODY@ return x + items.length; };
            }
            fn change() -> i32 { @CHANGE@ return 1; }
            on changed() { @HANDLER@ }
            struct S { n: i32, f: fn(i32) -> i32, fn call(self) -> i32 { return self.f(@ARGUMENT@); } }
            fn through(h: fn(i32) -> i32) -> i32 { return h(@ARGUMENT@); }
            var g: fn(i32) -> i32 = addTen;
            var hs: List<fn(i32) -> i32> = [addTen];
            var hm: Map<string, fn(i32) -> i32> = ["a": addTen];
            var ho: Option<fn(i32) -> i32> = None;
            var s = S { n: 1, f: addTen };
            export fn run() {
                @CODE@
                print(@AFTER@);
            }
            g = @G@;
            """;

    /// The module [#PROGRAM] imports, whose exported variable `g` another module calls through, and whose own
    /// functions change it (milestone 6 design 3.2: a read of another module's variable is a read of that module's
    /// place).
    private static final String OWNER = """
            fn addTen(x: i32) -> i32 { return x + 10; }
            export var g: fn(i32) -> i32 = addTen;
            export fn set(f: fn(i32) -> i32) { g = f; }
            export fn reset() { g = addTen; }
            """;

    /// The mortal value under test: a lambda holding the only reference to a list of three elements.
    private static final String MORTAL = "hitting([1, 2, 3])";

    private static final List<Place> PLACES = List.of(
            new Place("module variable", "print(g(@ARGUMENT@));", "g = addTen;", "g(1)", true),
            new Place("let local", "let h = g;\nprint(h(@ARGUMENT@));", "g = addTen;", "h(1)", false),
            new Place("var local", "var h = g;\nprint(h(@ARGUMENT@));", "g = addTen;", "h(1)", false),
            new Place("parameter", "print(through(g));", "g = addTen;", "g(1)", true),
            new Place(
                    "field of self",
                    "s = S { n: 1, f: g };\ng = addTen;\nprint(s.call());",
                    "s.f = addTen;",
                    "s.f(1)",
                    true),
            new Place(
                    "list element",
                    "hs[0] = g;\ng = addTen;\nprint(hs[0](@ARGUMENT@));",
                    "hs[0] = addTen;",
                    "hs[0](1)",
                    true),
            new Place(
                    "map value",
                    "hm[\"a\"] = g;\ng = addTen;\nprint(hm[\"a\"](@ARGUMENT@));",
                    "hm[\"a\"] = addTen;",
                    "hm[\"a\"](1)",
                    true),
            new Place(
                    "Option binding",
                    "ho = Some(g);\ng = addTen;\nprint(match ho { Some(h) => h(@ARGUMENT@), None => 0 });",
                    "ho = Some(addTen);",
                    "match ho { Some(h) => h(1), None => 0 }",
                    true),
            new Place(
                    "for var alias",
                    "hs[0] = g;\nfor var h in hs { print(h(@ARGUMENT@)); }",
                    "g = addTen;",
                    "hs[0](1)",
                    false),
            new Place(
                    "scoped parameter",
                    "let items = [1, 2, 3];\nprint(through(fn(x: i32) -> i32 { @BODY@ return x + items.length; }));",
                    "g = addTen;",
                    "g(1)",
                    true),
            new Place(
                    "imported variable",
                    "owner.set(g);\ng = addTen;\nprint(owner.g(@ARGUMENT@));",
                    "owner.reset();",
                    "owner.g(1)",
                    true));

    static Stream<Arguments> cases() {
        var cases = new ArrayList<Arguments>();
        for (var mortal : List.of(false, true)) {
            for (var place : PLACES) {
                for (var effect : Effect.values()) {
                    var name = (mortal ? "mortal, " : "named, ") + place.name() + ", " + effect.description;
                    var changed = effect != Effect.NONE && place.changeHitsPlace();
                    cases.add(Arguments.of(name, mortal, program(place, effect, mortal), changed ? "11" : "4"));
                }
            }
        }
        return cases.stream();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    void aCallThroughAPlaceKeepsItsCalleeAndExactCounts(String name, boolean mortal, String program, String after) {
        var lines = new ArrayList<String>();
        var builder = Engine.builder()
                .declareClass(CallbackFixtures.Callback.class)
                .declareClass(CallbackFixtures.Keeper.class)
                .declareEvent("changed");
        ApiAccess.factory().enableBorrowChecks(builder);
        var vm = builder.build().newVm(lines::add);
        vm.load(Source.of("owner.script", OWNER));
        vm.load(Source.of("callee.script", program));
        vm.function("callee", "run", Runnable.class).run();
        VmInvariants.check(vm);
        assertThat(lines).containsExactly("4", after);
    }

    private static String program(Place place, Effect effect, boolean mortal) {
        return PROGRAM.replace("@G@", mortal ? MORTAL : "hit")
                .replace("@CODE@", place.code())
                .replace("@AFTER@", place.after())
                .replace("@BODY@", bodyOf(place, effect))
                .replace("@CHANGE@", effect == Effect.ARGUMENT ? place.change() : "")
                .replace("@HANDLER@", effect == Effect.RAISE ? place.change() : "")
                .replace("@ARGUMENT@", effect == Effect.ARGUMENT ? "change()" : "1");
    }

    /// Returns the code the callee's body runs first for `effect`: the place's change, as it is or in a lambda
    /// passed to Java, which calls it back (design 5), or the raise of the event `changed`, whose declared
    /// handler makes the change (design 9.5).
    private static String bodyOf(Place place, Effect effect) {
        return switch (effect) {
            case BODY -> place.change();
            case CALLBACK -> "Keeper.runNow(fn() { " + place.change() + " });";
            case RAISE -> "events.changed.raise();";
            case NONE, ARGUMENT -> "";
        };
    }

    /// What replaces the place's value during the call.
    private enum Effect {
        NONE("no effect"),
        ARGUMENT("a later argument"),
        BODY("the callee's own body"),
        CALLBACK("a callback from Java that the callee's body calls"),
        RAISE("a handler of an event the callee's body raises");

        private final String description;

        Effect(String description) {
            this.description = description;
        }
    }

    /// A kind of place a callee is read from: the code of `run` that sets it up and calls through it
    /// (`@ARGUMENT@` is the call's argument), the statement that replaces its value, the place read afterwards,
    /// and whether that statement replaces the place itself rather than the value it was copied from.
    record Place(String name, String code, String change, String after, boolean changeHitsPlace) {}
}
