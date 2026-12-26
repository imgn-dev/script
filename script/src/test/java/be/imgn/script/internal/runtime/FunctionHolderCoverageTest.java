package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.internal.ApiAccess;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/// Table 1 of milestone 6 design 13: function scalars in every holder of design 2.4 × the replacement forms of
/// [CompoundReplacementCoverageTest], for each type of position holding a function. Each row runs twice: with
/// the named, immortal value of `addThree` in the module variable `g`, and with a mortal value that adds three
/// too, a lambda capturing a list of three elements, so that a missing or a second retain or release of it is a
/// wrong count in [VmInvariants#check]. The borrow checker is on. Its registry-entry row subscribes the value in
/// each replacement form instead, since a registry entry holds a function of an event's type only.
class FunctionHolderCoverageTest {

    /// The declarations every program starts with: `g` holds the value under test, which adds three, `addTen`
    /// is the other value replacements use, and `@` is `addThree` or a lambda of `addLength`.
    private static final String PRELUDE = """
            fn addThree(x: i32) -> i32 { return x + 3; }
            fn addTen(x: i32) -> i32 { return x + 10; }
            fn addLength(items: List<i32>) -> fn(i32) -> i32 { return fn(x) => x + items.length; }
            var g: fn(i32) -> i32 = @G@;
            let n = 1;
            """;

    /// The mortal value under test: a lambda holding the only reference to a list of three elements.
    private static final String MORTAL = "addLength([1, 2, 3])";

    private static final String FUNCTION = "fn(i32) -> i32";

    /// The program of the registry-entry row of table 1
    /// ([#aFunctionSubscribedInEachFormIsHeldByTheRegistryUntilCancelled]): `@G@` is the value under test, `@R@`
    /// the subscribed form and `@SITE@` the code that subscribes it.
    private static final String REGISTRY_PROGRAM = """
            fn reportThree(x: i32) { print("${x + 3}"); }
            fn reportTen(x: i32) { print("${x + 10}"); }
            fn reportLength(items: List<i32>) -> fn(i32) { return fn(x) => print("${x + items.length}"); }
            var g: fn(i32) = @G@;
            let n = 1;
            var handle: Option<Subscription> = None;
            fn make(i: i32) -> fn(i32) { if i == 0 { return g; } return reportTen; }
            fn keep(f: fn(i32)) { handle = Some(events.probe.subscribe(f)); }
            export fn run() {
                @SITE@
            }
            export fn stop() {
                if let Some(s) = handle { s.cancel(); }
            }
            """;

    private static final List<PositionType> POSITION_TYPES = List.of(
            new PositionType(
                    "function",
                    FUNCTION,
                    "",
                    "\"${v(1)}\"",
                    new Value("g", "4"),
                    List.of(),
                    List.of(new Value("addTen", "11"))),
            new PositionType(
                    "Option<function>",
                    "Option<" + FUNCTION + ">",
                    "",
                    "match v { Some(c) => \"${c(1)}\", None => \"None\" }",
                    new Value("Some(g)", "4"),
                    List.of(new Value("None", "None")),
                    List.of(new Value("Some(addTen)", "11"))),
            new PositionType(
                    "Result<function, E>",
                    "Result<" + FUNCTION + ", i32>",
                    "",
                    "match v { Ok(c) => \"${c(1)}\", Err(e) => \"Err(${e})\" }",
                    new Value("Ok(g)", "4"),
                    List.of(new Value("Err(2)", "Err(2)")),
                    List.of(new Value("Ok(addTen)", "11"))),
            new PositionType(
                    "sum type",
                    "U",
                    "enum U { F(" + FUNCTION + "), N }",
                    "match v { U.F(c) => \"${c(1)}\", U.N => \"N\" }",
                    new Value("U.F(g)", "4"),
                    List.of(new Value("U.N", "N")),
                    List.of(new Value("U.F(addTen)", "11"))),
            new PositionType(
                    "struct",
                    "B",
                    "struct B { n: i32, f: " + FUNCTION + " }",
                    "\"${v.f(1)}\"",
                    new Value("B { n: 1, f: g }", "4"),
                    List.of(),
                    List.of(new Value("B { n: 2, f: addTen }", "11"))));

    private static final List<Holder> HOLDERS = List.of(
            new Holder("let local", "", "let h: @T@ = @R@;\nprint(show(h));", ""),
            new Holder("var local", "", "var h: @T@ = @INIT@;\nh = @R@;\nprint(show(h));", "h"),
            new Holder("module variable", "var h: @T@ = make(1);", "h = @INIT@;\nh = @R@;\nprint(show(h));", "h"),
            new Holder("parameter", "fn pass(p: @T@) -> string { return show(p); }", "print(pass(@R@));", ""),
            new Holder(
                    "return",
                    "fn give(r: @T@) -> @T@ { var h: @T@ = @INIT@; h = r; return h; }",
                    "print(show(give(@R@)));",
                    ""),
            new Holder(
                    "field of a local",
                    "struct W { n: i32, f: @T@ }",
                    "var s = W { n: 1, f: @INIT@ };\ns.f = @R@;\nprint(show(s.f));",
                    "s.f"),
            new Holder("list element", "", "var xs: List<@T@> = [@INIT@];\nxs[0] = @R@;\nprint(show(xs[0]));", "xs[0]"),
            new Holder(
                    "array element", "", "var xs: Array<@T@> = [@INIT@];\nxs[0] = @R@;\nprint(show(xs[0]));", "xs[0]"),
            new Holder(
                    "map value",
                    "",
                    "var m: Map<string, @T@> = [\"a\": @INIT@];\nm[\"a\"] = @R@;\nprint(show(m[\"a\"]));",
                    "m[\"a\"]"),
            new Holder(
                    "field of an element",
                    "struct W { n: i32, f: @T@ }",
                    "var ws = [W { n: 1, f: @INIT@ }];\nws[0].f = @R@;\nprint(show(ws[0].f));",
                    "ws[0].f"),
            new Holder(
                    "nested element",
                    "",
                    "var gs: List<List<@T@>> = [[@INIT@]];\ngs[0][0] = @R@;\nprint(show(gs[0][0]));",
                    "gs[0][0]"),
            new Holder(
                    "for var alias",
                    "",
                    "var xs: List<@T@> = [@INIT@];\nfor var e in xs { e = @R@; }\nprint(show(xs[0]));",
                    "e"),
            new Holder(
                    "element of a module variable",
                    "var xs: List<@T@> = [];",
                    "xs.add(@INIT@);\nxs[0] = @R@;\nprint(show(xs[0]));",
                    "xs[0]"),
            new Holder(
                    "capture of a stored lambda",
                    "",
                    "let h: @T@ = @R@;\nvar ks: List<fn() -> string> = [fn() => show(h)];\nprint(ks[0]());",
                    ""),
            new Holder(
                    "hidden local of a match",
                    "fn wrap(v: @T@) -> Option<@T@> { return Some(v); }",
                    "match wrap(@R@) { Some(h) => print(show(h)), None => print(\"none\") }",
                    ""));

    static Stream<Arguments> cases() {
        var cases = new ArrayList<Arguments>();
        for (var mortal : List.of(false, true)) {
            for (var holder : HOLDERS) {
                for (var position : POSITION_TYPES) {
                    for (var replacement : replacementsOf(position, holder)) {
                        cases.add(Arguments.of(
                                (mortal ? "mortal, " : "named, ") + holder.name() + ", " + position.name() + ", "
                                        + replacement.text(),
                                mortal,
                                program(holder, position, replacement.text(), mortal),
                                replacement.shown()));
                    }
                }
            }
        }
        return cases.stream();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    void aFunctionInAHolderVerifiesPrintsItsValueAndKeepsExactCounts(
            String name, boolean mortal, String program, String expected) {
        var lines = new ArrayList<String>();
        var builder = Engine.builder();
        ApiAccess.factory().enableBorrowChecks(builder);
        var vm = builder.build().newVm(lines::add);
        vm.load(Source.of("holder.script", program));
        vm.function("holder", "run", Runnable.class).run();
        VmInvariants.check(vm);
        assertThat(lines).containsExactly(expected);
    }

    static Stream<Arguments> registryCases() {
        var forms = List.of(
                new Value("g", "4"),
                new Value("reportTen", "11"),
                new Value("make(0)", "4"),
                new Value("make(1)", "11"),
                new Value("if n > 0 { g } else { reportTen }", "4"),
                new Value("if n > 0 { reportTen } else { g }", "11"),
                new Value("match n { 1 => g, _ => reportTen }", "4"),
                new Value("match n { 1 => reportTen, _ => g }", "11"),
                new Value("fn(x) => g(x)", "4"));
        var sites = List.of(
                "handle = Some(events.probe.subscribe(@R@));",
                "let s = events.probe.subscribe(@R@);\nhandle = Some(s);",
                "keep(@R@);");
        var cases = new ArrayList<Arguments>();
        for (var mortal : List.of(false, true)) {
            for (var site : sites) {
                for (var form : forms) {
                    var program = REGISTRY_PROGRAM
                            .replace("@G@", mortal ? "reportLength([1, 2, 3])" : "reportThree")
                            .replace("@SITE@", site.replace("@R@", form.text()));
                    cases.add(Arguments.of(
                            (mortal ? "mortal, " : "named, ")
                                    + site.lines().toList().getLast() + ", " + form.text(),
                            program,
                            form.shown()));
                }
            }
        }
        return cases.stream();
    }

    /// A function subscribed in each replacement form, from a module variable, a local and a parameter, is held by
    /// the registry, a root of the recount (milestone 6 design 9.6), until it is cancelled: the counts are exact
    /// after the subscription, a raise and the cancellation, and a cancelled entry runs no more.
    @ParameterizedTest(name = "{0}")
    @MethodSource("registryCases")
    void aFunctionSubscribedInEachFormIsHeldByTheRegistryUntilCancelled(String name, String program, String expected) {
        var lines = new ArrayList<String>();
        var builder = Engine.builder().declareEvent("probe", ScriptType.I32);
        ApiAccess.factory().enableBorrowChecks(builder);
        var vm = builder.build().newVm(lines::add);
        vm.load(Source.of("holder.script", program));
        vm.function("holder", "run", Runnable.class).run();
        VmInvariants.check(vm);
        vm.raise("probe", 1);
        VmInvariants.check(vm);
        vm.function("holder", "stop", Runnable.class).run();
        VmInvariants.check(vm);
        vm.raise("probe", 1);

        assertThat(lines).containsExactly(expected);
        VmInvariants.check(vm);
    }

    /// Returns the replacements of a value of `position` in `holder`: each other value, the value under test,
    /// the place's own value, a call's result of each kind, and `if` and `match` values whose arms mix both
    /// kinds.
    private static List<Value> replacementsOf(PositionType position, Holder holder) {
        var other = position.others().getFirst();
        var initial = position.initial();
        var replacements = new ArrayList<Value>();
        replacements.addAll(position.without());
        replacements.addAll(position.others());
        replacements.add(initial);
        if (!holder.self().isEmpty()) {
            replacements.add(new Value(holder.self(), initial.shown()));
        }
        replacements.add(new Value("make(0)", initial.shown()));
        replacements.add(new Value("make(1)", other.shown()));
        replacements.add(
                new Value("if n > 0 { " + initial.text() + " } else { " + other.text() + " }", initial.shown()));
        replacements.add(new Value("if n > 0 { " + other.text() + " } else { " + initial.text() + " }", other.shown()));
        replacements.add(
                new Value("match n { 1 => " + initial.text() + ", _ => " + other.text() + " }", initial.shown()));
        replacements.add(
                new Value("match n { 1 => " + other.text() + ", _ => " + initial.text() + " }", other.shown()));
        return replacements;
    }

    /// Returns the program of `holder` with `replacement`: the prelude, with the mortal value in `g` if
    /// `mortal`, the declarations of the position type, `show`, `make` (the value under test for 0, the other
    /// value otherwise), the holder's declarations, and the exported function `run`, which the test calls.
    private static String program(Holder holder, PositionType position, String replacement, boolean mortal) {
        var type = position.type();
        var initial = position.initial().text();
        var other = position.others().getFirst().text();
        return PRELUDE.replace("@G@", mortal ? MORTAL : "addThree")
                + position.declarations() + "\n"
                + "fn show(v: " + type + ") -> string { return " + position.show() + "; }\n"
                + "fn make(i: i32) -> " + type + " { if i == 0 { return " + initial + "; } return " + other + "; }\n"
                + holder.fill(holder.moduleCode(), position, replacement) + "\n"
                + "export fn run() {\n"
                + holder.fill(holder.functionCode(), position, replacement) + "\n"
                + "}\n";
    }

    /// A value written in a program, and the text the function show gives of it.
    record Value(String text, String shown) {}

    /// A type of position holding a function: its declarations, how `show` prints it, the value holding `g`
    /// that a place starts with, values holding no function, and values holding another.
    record PositionType(
            String name,
            String type,
            String declarations,
            String show,
            Value initial,
            List<Value> without,
            List<Value> others) {}

    /// A place holding a value of a position type: the declarations at module level and the code of `run`, each
    /// a template where `@T@` is the type, `@INIT@` the initial value and `@R@` the replacement; and `self`,
    /// the place's own value as a replacement.
    record Holder(String name, String moduleCode, String functionCode, String self) {

        String fill(String template, PositionType position, String replacement) {
            return template.replace("@INIT@", position.initial().text())
                    .replace("@R@", replacement)
                    .replace("@T@", position.type());
        }
    }
}
