package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Engine;
import be.imgn.script.Source;
import be.imgn.script.internal.ApiAccess;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/// The replacement of a value whose type holds collections (milestone 5 design 2.6, changes of places),
/// over the product of the place holding it, the type of the value, and the value replacing it: in
/// particular a value that holds no collection where the old one held one (`None`, `Err`, a variant
/// without payload), or a collection of another type in the same pool slot. Each program loads (its class
/// verifies), prints what value semantics says, and leaves exact counts: the old value holds collections
/// that the module variables `keep`, `keepMap` and `keepArray` share, so a missing or a second release of
/// them shows in [VmInvariants#check]. The other operations that store, move, copy, compare or remove such
/// values run over collections mixing values with and without a collection. The borrow checker is on.
class CompoundReplacementCoverageTest {

    /// The declarations every program starts with, before those of its position type.
    private static final String PRELUDE = """
            enum U { L(List<i32>), A(Array<string>), M(Map<string, i32>), N }
            struct B { l: List<i32>, m: Map<string, i32> }
            var keep = [1, 2];
            var keepMap = ["a": 1];
            var keepArray: Array<string> = ["k"];
            let n = 1;
            """;

    private static final String SHOW_OPTION = "match v { Some(c) => \"Some(${c})\", None => \"None\" }";

    private static final String SHOW_RESULT = "match v { Ok(c) => \"Ok(${c})\", Err(e) => \"Err(${e})\" }";

    private static final String SHOW_SUM =
            "match v { U.L(l) => \"L(${l})\", U.A(a) => \"A(${a})\", U.M(m) => \"M(${m})\", U.N => \"N\" }";

    private static final List<PositionType> POSITION_TYPES = List.of(
            new PositionType(
                    "Option<List>",
                    "Option<List<i32>>",
                    SHOW_OPTION,
                    new Value("Some(keep)", "Some([1, 2])"),
                    List.of(new Value("None", "None")),
                    List.of(new Value("Some([3])", "Some([3])"))),
            new PositionType(
                    "Option<Map>",
                    "Option<Map<string, i32>>",
                    SHOW_OPTION,
                    new Value("Some(keepMap)", "Some([\"a\": 1])"),
                    List.of(new Value("None", "None")),
                    List.of(new Value("Some([\"b\": 2])", "Some([\"b\": 2])"))),
            new PositionType(
                    "Result<List, E>",
                    "Result<List<i32>, i32>",
                    SHOW_RESULT,
                    new Value("Ok(keep)", "Ok([1, 2])"),
                    List.of(new Value("Err(2)", "Err(2)")),
                    List.of(new Value("Ok([3])", "Ok([3])"))),
            new PositionType(
                    "Result<Map, E>",
                    "Result<Map<string, i32>, string>",
                    SHOW_RESULT,
                    new Value("Ok(keepMap)", "Ok([\"a\": 1])"),
                    List.of(new Value("Err(\"x\")", "Err(x)")),
                    List.of(new Value("Ok([\"b\": 2])", "Ok([\"b\": 2])"))),
            new PositionType(
                    "Result<T, List>",
                    "Result<i32, List<i32>>",
                    SHOW_RESULT,
                    new Value("Err(keep)", "Err([1, 2])"),
                    List.of(new Value("Ok(5)", "Ok(5)")),
                    List.of(new Value("Err([3])", "Err([3])"))),
            new PositionType(
                    "sum type from its list",
                    "U",
                    SHOW_SUM,
                    new Value("U.L(keep)", "L([1, 2])"),
                    List.of(new Value("U.N", "N")),
                    List.of(
                            new Value("U.M([\"b\": 2])", "M([\"b\": 2])"),
                            new Value("U.A([\"s\"])", "A([\"s\"])"),
                            new Value("U.L([3])", "L([3])"))),
            new PositionType(
                    "sum type from its map",
                    "U",
                    SHOW_SUM,
                    new Value("U.M(keepMap)", "M([\"a\": 1])"),
                    List.of(new Value("U.N", "N")),
                    List.of(
                            new Value("U.L([3])", "L([3])"),
                            new Value("U.A([\"s\"])", "A([\"s\"])"),
                            new Value("U.M([\"b\": 2])", "M([\"b\": 2])"))),
            new PositionType(
                    "sum type from its array",
                    "U",
                    SHOW_SUM,
                    new Value("U.A(keepArray)", "A([\"k\"])"),
                    List.of(new Value("U.N", "N")),
                    List.of(new Value("U.L([3])", "L([3])"), new Value("U.M([\"b\": 2])", "M([\"b\": 2])"))),
            new PositionType(
                    "Option<struct>",
                    "Option<B>",
                    "match v { Some(b) => \"Some(${b.l}, ${b.m})\", None => \"None\" }",
                    new Value("Some(B { l: keep, m: keepMap })", "Some([1, 2], [\"a\": 1])"),
                    List.of(new Value("None", "None")),
                    List.of(new Value("Some(B { l: [3], m: [\"b\": 2] })", "Some([3], [\"b\": 2])"))));

    private static final List<Holder> HOLDERS = List.of(
            new Holder("local", "", "var h: @T@ = @INIT@;\nh = @R@;\nprint(show(h));", "", "h"),
            new Holder("module variable", "var h: @T@ = @INIT@;", "h = @R@;\nprint(show(h));", "", "h"),
            new Holder(
                    "field of a local",
                    "struct W { n: i32, f: @T@ }",
                    "var s = W { n: 1, f: @INIT@ };\ns.f = @R@;\nprint(show(s.f));",
                    "",
                    "s.f"),
            new Holder(
                    "list element",
                    "",
                    "var xs: List<@T@> = [@INIT@];\nxs[0] = @R@;\nprint(show(xs[0]));",
                    "",
                    "xs[0]"),
            new Holder(
                    "array element",
                    "",
                    "var xs: Array<@T@> = [@INIT@];\nxs[0] = @R@;\nprint(show(xs[0]));",
                    "",
                    "xs[0]"),
            new Holder(
                    "map value",
                    "",
                    "var m: Map<string, @T@> = [\"a\": @INIT@];\nm[\"a\"] = @R@;\nprint(show(m[\"a\"]));",
                    "",
                    "m[\"a\"]"),
            new Holder(
                    "field of an element",
                    "struct W { n: i32, f: @T@ }",
                    "var ws = [W { n: 1, f: @INIT@ }];\nws[0].f = @R@;\nprint(show(ws[0].f));",
                    "",
                    "ws[0].f"),
            new Holder(
                    "nested element",
                    "",
                    "var g: List<List<@T@>> = [[@INIT@]];\ng[0][0] = @R@;\nprint(show(g[0][0]));",
                    "",
                    "g[0][0]"),
            new Holder(
                    "for var alias",
                    "",
                    "var xs: List<@T@> = [@INIT@];\nfor var e in xs { e = @R@; }\nprint(show(xs[0]));",
                    "",
                    "e"),
            new Holder(
                    "element of a module variable, at module level",
                    "var xs: List<@T@> = [@INIT@];",
                    "",
                    "xs[0] = @R@;\nprint(show(xs[0]));",
                    "xs[0]"));

    /// The other operations that store, move, copy, compare or remove values of a position type, on
    /// collections whose elements mix values without a collection (`@E@`) and values holding one (`@F@`).
    private static final String OPERATIONS = """
            fn showAll(xs: List<@T@>) -> string { var t = ""; for x in xs { t = t + show(x) + ";"; } return t; }
            fn run() {
                var xs: List<@T@> = [@F@, @E@, @F@];
                xs.add(@E@);
                xs.add(make(0));
                xs.insert(0, @E@);
                print(showAll(xs));
                let a = xs.removeAt(0);
                print(show(a));
                let b = xs.swapRemove(0);
                print(show(b));
                match xs.removeLast() { Some(c) => { print(show(c)); }, None => {} }
                match xs.get(1) { Some(c) => { print(show(c)); }, None => {} }
                let back = xs.toArray().toList();
                print(showAll(back));
                print(xs == back);
                print(xs == [@E@]);
                let filled: List<@T@> = List.filled(2, @E@);
                let array: Array<@T@> = Array.filled(2, make(0));
                print(showAll(filled) + showAll(array.toList()));
                for var e in xs { e = @E@; }
                print(showAll(xs));
                var m: Map<string, @T@> = ["a": @F@, "b": @E@];
                m["c"] = @E@;
                m["d"] = make(1);
                m["a"] = @E@;
                match m.remove("d") { Some(c) => { print(show(c)); }, None => {} }
                match m.get("c") { Some(c) => { print(show(c)); }, None => {} }
                for k, var v in m { v = @F@; }
                print(show(m["a"]));
                print(m == ["a": @F@, "b": @F@, "c": @F@]);
                var o: Option<@T@> = Some(@E@);
                o = None;
                o = Some(@F@);
                match o { Some(c) => { print(show(c)); }, None => {} }
                let nested: List<List<@T@>> = [[@E@], [@F@]];
                print(showAll(nested[0]) + showAll(nested[1]));
                m.clear();
                xs.clear();
            }
            run();
            """;

    static Stream<Arguments> cases() {
        var cases = new ArrayList<Arguments>();
        for (var holder : HOLDERS) {
            for (var position : POSITION_TYPES) {
                for (var replacement : replacementsOf(position, holder)) {
                    cases.add(Arguments.of(
                            holder.name() + ", " + position.name() + ", " + replacement.text(),
                            program(holder, position, replacement.text()),
                            replacement.shown()));
                }
            }
        }
        return cases.stream();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    void aReplacementVerifiesPrintsItsValueAndReleasesTheOldOneOnce(String name, String program, String expected) {
        var lines = new ArrayList<String>();
        var builder = Engine.builder();
        ApiAccess.factory().enableBorrowChecks(builder);
        var vm = builder.build().newVm(lines::add);
        vm.load(Source.of("replacement.script", program));
        VmInvariants.check(vm);
        assertThat(lines).containsExactly(expected);
    }

    static Stream<Arguments> positionTypes() {
        return POSITION_TYPES.stream().map(position -> Arguments.of(position.name(), position));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("positionTypes")
    void theOtherOperationsVerifyAndPrintTheirValues(String name, PositionType position) {
        var empty = position.withoutCollection().getFirst();
        var full = position.holding().getFirst();
        var text = OPERATIONS
                .replace("@E@", empty.text())
                .replace("@F@", full.text())
                .replace("@T@", position.type());
        var lines = new ArrayList<String>();
        var builder = Engine.builder();
        ApiAccess.factory().enableBorrowChecks(builder);
        var vm = builder.build().newVm(lines::add);
        vm.load(Source.of("operations.script", program(position, text)));
        VmInvariants.check(vm);
        var e = empty.shown();
        var f = full.shown();
        assertThat(lines)
                .containsExactly(
                        e + ";" + f + ";" + e + ";" + f + ";" + e + ";" + e + ";",
                        e,
                        f,
                        e,
                        e,
                        e + ";" + e + ";" + f + ";",
                        "true",
                        "false",
                        e + ";" + e + ";" + e + ";" + e + ";",
                        e + ";" + e + ";" + e + ";",
                        f,
                        e,
                        f,
                        "true",
                        f,
                        e + ";" + f + ";");
    }

    /// Returns the replacements of a value of `position` in `holder`: each value without a collection and each
    /// holding one, the place's own value, a call's result of each kind, and `if` and `match` values whose arms
    /// mix both kinds, each taking either.
    private static List<Value> replacementsOf(PositionType position, Holder holder) {
        var empty = position.withoutCollection().getFirst();
        var full = position.holding().getFirst();
        var replacements = new ArrayList<Value>();
        replacements.addAll(position.withoutCollection());
        replacements.addAll(position.holding());
        replacements.add(new Value(holder.self(), position.initial().shown()));
        replacements.add(new Value("make(0)", empty.shown()));
        replacements.add(new Value("make(1)", full.shown()));
        replacements.add(new Value("if n > 0 { " + empty.text() + " } else { " + full.text() + " }", empty.shown()));
        replacements.add(new Value("if n > 0 { " + full.text() + " } else { " + empty.text() + " }", full.shown()));
        replacements.add(new Value("match n { 1 => " + empty.text() + ", _ => " + full.text() + " }", empty.shown()));
        replacements.add(new Value("match n { 1 => " + full.text() + ", _ => " + empty.text() + " }", full.shown()));
        return replacements;
    }

    private static String program(Holder holder, PositionType position, String replacement) {
        return program(position, holder.program(position, replacement));
    }

    /// Returns `code` after the prelude and the functions `show` and `make` of `position`.
    private static String program(PositionType position, String code) {
        var empty = position.withoutCollection().getFirst().text();
        var full = position.holding().getFirst().text();
        var type = position.type();
        return PRELUDE
                + "fn show(v: " + type + ") -> string { return " + position.show() + "; }\n"
                + "fn make(i: i32) -> " + type + " { if i == 0 { return " + empty + "; } return " + full + "; }\n"
                + code;
    }

    /// A value written in a program, and the text the function show gives of it.
    record Value(String text, String shown) {}

    /// A type of value holding collections: the value a place starts with, which holds the shared collections,
    /// replacements that hold no collection, and replacements that do.
    record PositionType(
            String name, String type, String show, Value initial, List<Value> withoutCollection, List<Value> holding) {}

    /// A place holding a value of a position type: the declarations at module level, the code of the
    /// function `run`, and the code after its call, each a template where `@T@` is the type, `@INIT@` the
    /// initial value and `@R@` the replacement; and `self`, the place's own value as a replacement.
    record Holder(String name, String moduleCode, String functionCode, String afterCode, String self) {

        String program(PositionType position, String replacement) {
            UnaryOperator<String> fill =
                    template -> template.replace("@INIT@", position.initial().text())
                            .replace("@R@", replacement)
                            .replace("@T@", position.type());
            return fill.apply(moduleCode) + "\nfn run() {\n" + fill.apply(functionCode) + "\n}\nrun();\n"
                    + fill.apply(afterCode);
        }
    }
}
