package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.CompilationException;
import be.imgn.script.Diagnostic;
import be.imgn.script.Engine;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import be.imgn.script.internal.ApiAccess;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/// Every construct of milestone 5 design 2.6 that reads an operand and runs later code before the operand's
/// use, with a write through a `for var` alias in that later code: either E0289 rejects it, and with E0289 off
/// the borrow checker sees the lent collection change (or the construct copies what it read, so the program
/// prints what value semantics says), or it compiles and prints what value semantics says, under the borrow
/// checker. Each program prints one line per iteration of the loop; the first iteration shows the value read
/// before the write.
class AliasWriteCoverageTest {

    /// What happens to a construct's alias write.
    enum Outcome {
        /// E0289; with E0289 off, the borrow checker fails.
        REJECTED_AND_CHECKED,
        /// E0289, conservatively; with E0289 off, the construct copied or retained what it read, and the
        /// program prints what value semantics says.
        REJECTED_AND_SAFE,
        /// No E0289: the construct copies, retains or finishes what it read before the later code runs, and the
        /// program prints what value semantics says.
        ACCEPTED_AND_SAFE
    }

    private static final String CALLEE = "fn f(v: List<i32>, n: i32) -> i32 { return v[0] + n; }\n";

    private static final String NESTED_CALLEE = "fn f(v: List<List<i32>>, n: i32) -> i32 { return v[0][0] + n; }\n";

    private static final String BAG = """
            struct S {
                items: List<i32>
                fn first(self, n: i32) -> i32 { return self.items[0] + n; }
                operator +(self, n: i32) -> i32 { return self.items[0] + n; }
                operator -(self) -> i32 { return self.items[0]; }
                fn toString(self) -> string { return "${self.items[0]}"; }
            }
            var ss = [S { items: [1, 2] }];
            """;

    static Stream<Arguments> constructs() {
        return Stream.of(
                arguments("call", Outcome.REJECTED_AND_CHECKED, CALLEE + """
                        var xs = [1, 2];
                        for var x in xs { print(f(xs, { x = 100; 0 })); }
                        """, ""),
                arguments("call through a nested alias", Outcome.REJECTED_AND_CHECKED, NESTED_CALLEE + """
                        var g = [[1, 2]];
                        for var r in g { for var c in r { print(f(g, { c = 100; 0 })); } }
                        """, ""),
                arguments("call through three levels", Outcome.REJECTED_AND_CHECKED, """
                        fn f(v: List<List<List<i32>>>, n: i32) -> i32 { return v[0][0][0] + n; }
                        var g = [[[1, 2]]];
                        for var a in g { for var b in a { for var c in b { print(f(g, { c = 100; 0 })); } } }
                        """, ""),
                arguments("method call on the alias", Outcome.REJECTED_AND_CHECKED, BAG + """
                        for var s in ss { for var c in s.items { print(s.first({ c = 100; 0 })); } }
                        """, ""),
                arguments("method call on an element", Outcome.REJECTED_AND_SAFE, BAG + """
                        for var s in ss { for var c in s.items { print(ss[0].first({ c = 100; 0 })); } }
                        """, "1 | 100"),
                arguments("operator definition", Outcome.REJECTED_AND_SAFE, BAG + """
                        for var s in ss { for var c in s.items { print(ss[0] + { c = 100; 0 }); } }
                        """, "1 | 100"),
                arguments("unary operator definition", Outcome.ACCEPTED_AND_SAFE, BAG + """
                        for var s in ss { for var c in s.items { print(-ss[0] + { c = 100; 0 }); } }
                        """, "1 | 100"),
                arguments("== on collections", Outcome.REJECTED_AND_CHECKED, """
                        var xs = [1, 2];
                        for var x in xs { let same = xs == { x = 9; [9, 2] }; print(same); }
                        """, ""),
                arguments("== through a nested alias", Outcome.REJECTED_AND_CHECKED, """
                        var g = [[1, 2]];
                        for var r in g { for var c in r { let same = g == { c = 9; [[9, 2]] }; print(same); } }
                        """, ""),
                arguments("== on structs holding collections", Outcome.REJECTED_AND_SAFE, BAG + """
                        for var s in ss {
                            for var c in s.items { let same = ss[0] == { c = 9; S { items: [9, 2] } }; print(same); }
                        }
                        """, "false | true"),
                arguments("interpolation", Outcome.ACCEPTED_AND_SAFE, BAG + """
                        for var s in ss { for var c in s.items { print("${ss[0]} ${ { c = 100; 0 } }"); } }
                        """, "1 0 | 100 0"),
                arguments("text form", Outcome.ACCEPTED_AND_SAFE, """
                        var xs = [1, 2];
                        for var x in xs { print(string(xs) + { x = 9; "" }); }
                        """, "[1, 2] | [9, 2]"),
                arguments("list literal", Outcome.REJECTED_AND_SAFE, """
                        var g = [[1, 2]];
                        for var r in g { for var c in r { let l = [r, { c = 100; [0] }]; print(l[0][0]); } }
                        """, "1 | 100"),
                arguments("map literal", Outcome.REJECTED_AND_SAFE, """
                        var g = [[1, 2]];
                        for var r in g {
                            for var c in r { let m = ["a": r, "b": { c = 100; [0] }]; print(m["a"][0]); }
                        }
                        """, "1 | 100"),
                arguments("struct construction", Outcome.REJECTED_AND_SAFE, """
                        struct P { items: List<i32>, n: i32 }
                        var g = [[1, 2]];
                        for var r in g {
                            for var c in r { let p = P { items: r, n: { c = 100; 0 } }; print(p.items[0]); }
                        }
                        """, "1 | 100"),
                arguments("variant construction", Outcome.REJECTED_AND_SAFE, """
                        enum E { A(List<i32>, i32), B }
                        var g = [[1, 2]];
                        for var r in g {
                            for var c in r {
                                let e = E.A(r, { c = 100; 0 });
                                match e { E.A(l, _) => { print(l[0]); }, E.B => {} }
                            }
                        }
                        """, "1 | 100"),
                arguments("index", Outcome.REJECTED_AND_CHECKED, """
                        var xs = [1, 2];
                        for var x in xs { print(xs[{ x = 9; 0 }]); }
                        """, ""),
                arguments("index of an outer collection", Outcome.REJECTED_AND_CHECKED, """
                        var g = [[1, 2]];
                        for var r in g { for var c in r { print(g[{ c = 9; 0 }][0]); } }
                        """, ""),
                arguments("index of an element", Outcome.REJECTED_AND_SAFE, """
                        var g = [[1, 2]];
                        for var r in g { for var c in r { print(g[0][{ c = 9; 0 }]); } }
                        """, "1 | 9"),
                arguments("get", Outcome.REJECTED_AND_CHECKED, """
                        var xs = [1, 2];
                        for var x in xs { match xs.get({ x = 9; 0 }) { Some(n) => { print(n); }, None => {} } }
                        """, ""),
                arguments("map get", Outcome.REJECTED_AND_CHECKED, """
                        var m = ["a": 1];
                        for k, var v in m { match m.get({ v = 9; k }) { Some(n) => { print(n); }, None => {} } }
                        """, ""),
                arguments("map contains", Outcome.REJECTED_AND_CHECKED, """
                        var m = ["a": 1];
                        for k, var v in m { print(m.contains({ v = 9; k })); }
                        """, ""),
                arguments("result of get as an operand", Outcome.ACCEPTED_AND_SAFE, """
                        fn g(o: Option<List<i32>>, n: i32) -> i32 {
                            match o { Some(l) => { return l[0] + n; }, None => { return -1; } }
                        }
                        var gl = [[1, 2]];
                        for var r in gl { for var c in r { print(g(gl.get(0), { c = 100; 0 })); } }
                        """, "1 | 100"),
                arguments("compound assignment", Outcome.ACCEPTED_AND_SAFE, """
                        var xs = [1, 2];
                        for var x in xs { xs[0] += { x = 9; 1 }; print(xs); }
                        """, "[2, 2] | [3, 9]"),
                arguments("store whose value reads first", Outcome.ACCEPTED_AND_SAFE, """
                        var g = [[1, 2]];
                        var ys = [[0]];
                        for var r in g { for var c in r { ys[0] = [r[0], { c = 100; 0 }]; print(ys); } }
                        """, "[[1, 0]] | [[100, 0]]"),
                arguments("insert", Outcome.ACCEPTED_AND_SAFE, """
                        var g = [[1, 2]];
                        var ys = [[0]];
                        for var r in g { for var c in r { ys.insert({ c = 100; 0 }, r); print(ys[0]); } }
                        """, "[100, 2] | [100, 100]"),
                arguments("filled", Outcome.ACCEPTED_AND_SAFE, """
                        var g = [[1, 2]];
                        for var r in g {
                            for var c in r { let l = List.filled(1, r); c = 100; print(l[0][0]); }
                        }
                        """, "1 | 100"),
                arguments("match guard", Outcome.REJECTED_AND_CHECKED, """
                        var xs = [1, 2];
                        for var e in xs {
                            match xs { l if { e = 100; false } => { print(0); }, l => { print(l[0]); }, }
                        }
                        """, ""),
                arguments("match value guard", Outcome.REJECTED_AND_CHECKED, """
                        var xs = [1, 2];
                        for var e in xs { let n = match xs { l if { e = 100; false } => 0, l => l[0] }; print(n); }
                        """, ""),
                arguments("match guard through a nested alias", Outcome.REJECTED_AND_CHECKED, """
                        var g = [[1, 2]];
                        for var r in g {
                            for var c in r {
                                match g { l if { c = 100; false } => { print(0); }, l => { print(l[0][0]); }, }
                            }
                        }
                        """, ""),
                arguments("match guard on an element", Outcome.REJECTED_AND_SAFE, """
                        var zs = [[1, 2]];
                        for var r in zs {
                            for var c in r {
                                match zs[0] { l if { c = 100; false } => { print(0); }, l => { print(l[0]); }, }
                            }
                        }
                        """, "1 | 100"),
                arguments("if let", Outcome.ACCEPTED_AND_SAFE, """
                        var xs = [[1, 2]];
                        for var r in xs { if let Some(l) = xs.get(0) { r[0] = 100; print(l[0]); } }
                        """, "1"),
                arguments("loop source", Outcome.REJECTED_AND_CHECKED, """
                        fn f(v: List<i32>, n: i32) -> List<i32> { return v; }
                        var xs = [1, 2];
                        for var x in xs { for e in f(xs, { x = 100; 0 }) { print(e); } }
                        """, ""),
                arguments("live loop body", Outcome.ACCEPTED_AND_SAFE, """
                        var xs = [1, 2];
                        for var x in xs { for e in xs { x = 100; print(e); } }
                        """, "1 | 2 | 100 | 100"),
                arguments("while condition", Outcome.REJECTED_AND_CHECKED, CALLEE + """
                        var xs = [1, 2];
                        for var x in xs { var k = 0; while k < f(xs, { x = 100; 0 }) - 99 { k += 1; } print(k); }
                        """, ""),
                arguments("return value", Outcome.REJECTED_AND_CHECKED, CALLEE + """
                        var xs = [1, 2];
                        fn h() -> i32 { for var x in xs { return f(xs, { x = 100; 0 }); } return 0; }
                        print(h());
                        """, ""),
                arguments("block holding only a value", Outcome.REJECTED_AND_CHECKED, CALLEE + """
                        var xs = [1, 2];
                        for var x in xs { print(f({ xs }, { x = 100; 0 })); }
                        """, ""),
                arguments("block value", Outcome.ACCEPTED_AND_SAFE, CALLEE + """
                        var xs = [1, 2];
                        for var x in xs { print(f({ let t = 0; xs }, { x = 100; 0 })); }
                        """, "1 | 100"),
                arguments("if value", Outcome.ACCEPTED_AND_SAFE, CALLEE + """
                        var xs = [1, 2];
                        for var x in xs { print(f(if true { xs } else { [] }, { x = 100; 0 })); }
                        """, "1 | 100"),
                arguments("match value", Outcome.ACCEPTED_AND_SAFE, CALLEE + """
                        var xs = [1, 2];
                        for var x in xs { print(f(match 0 { _ => xs }, { x = 100; 0 })); }
                        """, "1 | 100"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("constructs")
    void anAliasWriteInLaterCodeIsRejectedOrChangesNothingRead(
            String construct, Outcome outcome, String text, String expected) {
        if (outcome == Outcome.ACCEPTED_AND_SAFE) {
            assertThat(run(true, text)).isEqualTo(expected);
            return;
        }
        assertThatThrownBy(() -> run(true, text))
                .isInstanceOfSatisfying(
                        CompilationException.class,
                        failure -> assertThat(failure.diagnostics())
                                .extracting(Diagnostic::code)
                                .containsExactly("E0289"));
        if (outcome == Outcome.REJECTED_AND_SAFE) {
            assertThat(run(false, text)).isEqualTo(expected);
        } else {
            assertThatThrownBy(() -> run(false, text))
                    .isInstanceOf(AssertionError.class)
                    .hasMessageStartingWith("borrow check: ");
        }
    }

    /// A snippet is checked as a module is.
    @ParameterizedTest(name = "E0289 {0}")
    @MethodSource("bothSettings")
    void aSnippetsAliasWriteIsRejectedOrChecked(boolean aliasWriteCheck) {
        var vm = vm(aliasWriteCheck, new ArrayList<>());
        var text = """
                var xs = [1, 2];
                var n = 0;
                for var x in xs { let same = xs == { x = 9; [9, 2] }; if same { n += 1; } }
                n
                """;
        if (aliasWriteCheck) {
            assertThatThrownBy(() -> vm.evaluate(text))
                    .isInstanceOfSatisfying(
                            CompilationException.class,
                            failure -> assertThat(failure.diagnostics())
                                    .extracting(Diagnostic::code)
                                    .containsExactly("E0289"));
        } else {
            assertThatThrownBy(() -> vm.evaluate(text))
                    .isInstanceOf(AssertionError.class)
                    .hasMessageStartingWith("borrow check: ");
        }
    }

    static Stream<Boolean> bothSettings() {
        return Stream.of(true, false);
    }

    private static Arguments arguments(String construct, Outcome outcome, String text, String expected) {
        return Arguments.of(construct, outcome, text, expected);
    }

    /// Loads `text` into a VM whose engine has the borrow checker on, and E0289 as `aliasWriteCheck` says;
    /// returns what it printed, the lines joined by ` | `.
    private static String run(boolean aliasWriteCheck, String text) {
        var lines = new ArrayList<String>();
        var vm = vm(aliasWriteCheck, lines);
        vm.load(Source.of("coverage.script", text));
        VmInvariants.check(vm);
        return String.join(" | ", lines);
    }

    private static Vm vm(boolean aliasWriteCheck, List<String> lines) {
        var builder = Engine.builder();
        var api = ApiAccess.factory();
        api.enableBorrowChecks(builder);
        if (!aliasWriteCheck) {
            api.disableAliasWriteCheck(builder);
        }
        return builder.build().newVm(lines::add);
    }
}
