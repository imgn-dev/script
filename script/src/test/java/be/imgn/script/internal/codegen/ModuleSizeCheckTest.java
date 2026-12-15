package be.imgn.script.internal.codegen;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Diagnostic;
import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.compiler.CompilerSettings;
import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.java.DeclaredClass;
import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.lowering.Lowerer;
import be.imgn.script.internal.patterns.CellFixtures;
import be.imgn.script.internal.runtime.ScriptStacks;
import be.imgn.script.internal.semantics.BoundModule;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.Checker;
import be.imgn.script.internal.semantics.MemberFixtures;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.semantics.TypeFixtures;
import be.imgn.script.internal.syntax.Lexer;
import be.imgn.script.internal.syntax.Parser;
import be.imgn.script.internal.syntax.SourceText;
import be.imgn.script.internal.vm.EngineDefinitions;
import be.imgn.script.internal.vm.GlobalScope;
import be.imgn.script.internal.vm.GlobalState;
import be.imgn.script.internal.vm.Signature.FunctionSignature;
import java.io.IOException;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.invoke.MethodHandles;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.IntBinaryOperator;
import java.util.function.IntPredicate;
import java.util.function.IntSupplier;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class ModuleSizeCheckTest {

    /// The constant-pool entries of a Java member referenced (its reference, name and type, name, descriptor and one
    /// more) and of its owner class (the class and its name), as `ModuleSizeCheck` counts them.
    private static final int ENTRIES_OF_A_MEMBER_AND_ITS_OWNER = 7;

    /// The constant-pool entry of the type of a kind of linkage constant, its descriptor, which every constant of the
    /// kind shares and `ModuleSizeCheck` counts in its fixed entries.
    private static final int ENTRIES_OF_A_LINKAGE_TYPE = 1;

    /// How many times the cases that measure a kind of code repeat it, and twice as many.
    private static final int MEASURED_REPETITIONS = 8;

    /// The most the estimate of a kind of code may exceed its real code by: three halves of it.
    private static final int MAXIMUM_RATIO_NUMERATOR = 3;

    private static final int MAXIMUM_RATIO_DENOMINATOR = 2;

    /// More locals than a one-byte index reaches.
    private static final int MANY_LOCALS = 300;

    /// Fewer functions than the script suite holds that compile without an engine.
    private static final int MINIMUM_SUITE_FUNCTIONS = 500;

    /// The scope the script suite's functions are compiled in: no definitions, but the events of the suite's
    /// engines whose types it declares, `moved` taking the record [RecordFixtures.Mark] mapped to `vec3`.
    private static final GlobalScope SUITE_SCOPE = ApiAccess.factory()
            .runtimeOf(Engine.builder()
                    .mapRecord(RecordFixtures.Mark.class, "vec3")
                    .declareEvent("tick", ScriptType.F32)
                    .declareEvent("named", ScriptType.STRING)
                    .declareEvent("moved", ScriptType.of(RecordFixtures.Mark.class))
                    .build()
                    .newVm(_ -> {}))
            .globals()
            .scope();

    /// The types and the function the struct and sum type cases use: a struct of every register kind, and a sum
    /// type whose variants share the pools.
    private static final String STRUCT_DECLARATIONS = """
            struct Wide { a: i32, b: f32, c: string, d: bool }
            enum Event { Miss(i32), Hit { at: f32, by: string }, Idle }
            fn made(n: i32) -> Wide { return Wide { a: n, b: f32(n), c: "${n}", d: n > 0 }; }
            """;

    /// What the loop cases iterate besides parameters: a module variable a function changes, and fresh lists;
    /// and the functions, values and holders of the function cases.
    private static final String LOOP_DECLARATIONS = """
            var cells = [1, 2];
            fn grow() -> i32 { cells.add(3); return 0; }
            fn grid() -> List<List<i32>> { return [[1, 2], [3]]; }
            fn twice(x: i32) -> i32 { return x * 2; }
            fn applied(f: fn(i32) -> i32) -> i32 { return f(1); }
            fn positive(x: i32) -> bool { return x > 0; }
            const picked: fn(i32) -> i32 = twice;
            var current: fn(i32) -> i32 = twice;
            var handlers: List<fn(i32) -> i32> = [twice];
            var maker: fn(i32) -> Wide = made;
            struct Hook { f: fn(i32) -> i32 }
            """;

    /// The nodes with the largest code: the estimate must still cover the real code of each.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "{ let a = \"a\"; let b = \"b\"; print(a < b); }",
                "{ let a = \"a\"; let b = \"b\"; print(a >= b == (a != b)); }",
                "{ let x = 1.5; print(x.isNaN() && x.isFinite()); }",
                "{ let n = 1; print(\"${n}${n}${n}${n}${n}${n}${n}${n}${n}${n}${n}${n}\"); }",
                "{ let n = 1; print(\"${n}:${1.5}:${true}\"); }",
                "{ let x = 1.5; print(i32(x) / 3 % 2 + i32(f32(2) * x)); }",
                "{ var n = 1; n >>>= ~n ^ 7 | n & 3 << 2; print(n); }",
                "{ let s = \" abc \"; print(s.trim().substring(1, s.length - 1).contains(\"b\")); }",
                "{ let f = 1.5; print(-f % 2.0 != f && f >= 0.5 || !(f < 1.0)); }",
                "{ let s: string? = null; let t = \"a\"; print(s == t || null != s); }"
            })
    void theEstimateCoversTheRealCodeOfTheLargestNodes(String text) {
        var statement = lower(text).statements().getFirst();

        assertThat(ModuleSizeCheck.estimateBytes(statement)).isGreaterThanOrEqualTo(initializerCodeLength(text));
    }

    /// Collection loops (milestone 5 design 5.2), over a struct list whose columns are hoisted, a protected module
    /// variable, an owned temporary, and nested with exits, `for var` loops with a live loop, field writes, a
    /// nested place and a loop over an element, and loops over maps with lookups, insertions and removals: the
    /// estimate must still cover their real code, with and without the borrow checker, whose version checks hold
    /// the loop's source.
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "for i, w in ws { if w.d { s += w.a + i32(w.b) + w.c.length + i; } }                | false",
                "for i, w in ws { if w.d { s += w.a + i32(w.b) + w.c.length + i; } }                | true",
                "var m = [ws[0]: 1]; for w, var n in m { n += w.a; if m.contains(w) { s += m[w]; } }    | false",
                "var m = [ws[0]: 1]; for w, var n in m { n += w.a; if m.contains(w) { s += m[w]; } }    | true",
                "var m = [Event.Idle: rows]; for e, r in m { m[e] = []; s += r.length; m.remove(e); } | false",
                "var m = [Event.Idle: rows]; for e, r in m { m[e] = []; s += r.length; m.remove(e); } | true",
                "for c in cells { s += c + grow(); }                                                  | false",
                "for c in cells { s += c + grow(); }                                                  | true",
                "for x in grid()[1] { for y in grid()[0] { if x > y { break; } s += y; } continue; } | false",
                "for x in grid()[1] { for y in grid()[0] { if x > y { break; } s += y; } continue; } | true",
                "for row in rows { for _, v in row { if v < 0 { return v; } s += v; } }              | false",
                "for row in rows { for _, v in row { if v < 0 { return v; } s += v; } }              | true",
                "for i, var c in cells { c += i; for d in cells { s += d + c; } }                  | false",
                "for i, var c in cells { c += i; for d in cells { s += d + c; } }                  | true",
                "var l = ws; for var w in l { w.a += 1; w.c = \"x\"; if w.d { break; } }          | false",
                "var l = ws; for var w in l { w.a += 1; w.c = \"x\"; if w.d { break; } }          | true",
                "var g = grid(); for var x in g[1] { x += g[0][0]; s += x; }                      | false",
                "var g = grid(); for var x in g[1] { x += g[0][0]; s += x; }                      | true",
                "var g = grid(); for var r in g { for x in g[0] { s += x; r.add(1); } }           | false",
                "var g = grid(); for var r in g { for x in g[0] { s += x; r.add(1); } }           | true",
            })
    void theEstimateCoversTheRealCodeOfCollectionLoops(String loop, boolean borrowChecks) {
        var settings = borrowChecks ? CompilerSettings.PRODUCTION.withBorrowChecks() : CompilerSettings.PRODUCTION;
        var text = STRUCT_DECLARATIONS + LOOP_DECLARATIONS
                + "fn f(ws: List<Wide>, rows: List<List<i32>>) -> i32 {\n    var s = 0;\n    " + loop
                + "\n    return s;\n}\n";
        var source = new SourceText("test.script", text);
        var bag = new DiagnosticBag(source);
        var module =
                Checker.check(Parser.parse(source, Lexer.tokenize(source, bag), bag), "test", GlobalScope.EMPTY, bag);
        assertThat(bag.hasErrors()).as("%s", bag.diagnostics()).isFalse();
        var lowered = Lowerer.lower(module, GlobalScope.EMPTY.javaClasses().structRecords(), settings);
        var function = lowered.functions().stream()
                .filter(candidate -> candidate.symbol().name().equals("f"))
                .findFirst()
                .orElseThrow();
        var result = Compiler.compile(Source.of("test.script", text), "test", GlobalScope.EMPTY, settings);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var model = ClassFile.of().parse(result.classes().getFirst().classBytes());

        assertThat(ModuleSizeCheck.estimateOf(function).shortJumpBytes())
                .isGreaterThanOrEqualTo(codeLength(model, "f"));
        assertThat(ModuleSizeCheck.estimateConstantPoolEntries(lowered, GlobalScope.EMPTY.javaClasses()))
                .isGreaterThanOrEqualTo(model.constantPool().size());
    }

    /// The collection operations besides loops (milestone 5 design 5.4): element reads and writes through nested
    /// places, ownership (copies into locals, assignments that release, compound values holding lists, results of
    /// calls, `get` matched), the length changes and removals, `filled` and the conversions, map lookups,
    /// insertions and removals through the helpers, and `==` and text forms through theirs. The estimate must
    /// still cover their real code and the class's constant pool, with and without the borrow checker.
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "var g = grid(); g[1][0] += ws[0].a; vs[0].c = \"x\"; s += g[0][1] + rows[1].length;  | false",
                "var g = grid(); g[1][0] += ws[0].a; vs[0].c = \"x\"; s += g[0][1] + rows[1].length;  | true",
                "var copy = rows; copy[0].add(1); rs = copy; cells = [s, 2]; s += copy.length;      | false",
                "var copy = rows; copy[0].add(1); rs = copy; cells = [s, 2]; s += copy.length;      | true",
                "var b = Bag { items: cells, n: 1 }; b.items.add(2); var bs = [b, b]; s += bs[1].items[0]; | false",
                "var b = Bag { items: cells, n: 1 }; b.items.add(2); var bs = [b, b]; s += bs[1].items[0]; | true",
                "s += match rows.get(0) { Some(r) if r.length > 1 => r[0], Some(r) => r.length, None => 0 }; | false",
                "s += match rows.get(0) { Some(r) if r.length > 1 => r[0], Some(r) => r.length, None => 0 }; | true",
                "rs.insert(0, [1]); s += rs.removeAt(1).length + rs.swapRemove(0).length; rs.clear();    | false",
                "rs.insert(0, [1]); s += rs.removeAt(1).length + rs.swapRemove(0).length; rs.clear();    | true",
                "let f = List.filled(3, cells); s += f.toArray().toList()[2].length + Array.filled(2, 0)[1]; | false",
                "let f = List.filled(3, cells); s += f.toArray().toList()[2].length + Array.filled(2, 0)[1]; | true",
                "var m = [\"a\": rows]; m[\"b\"] = []; m[\"a\"][0].add(2); s += m[\"a\"].length + m.length;  | false",
                "var m = [\"a\": rows]; m[\"b\"] = []; m[\"a\"][0].add(2); s += m[\"a\"].length + m.length;  | true",
                "var m = [ws[0]: 1]; m[ws[0]] += 1; s += match m.remove(ws[0]) { Some(n) => n, None => 0 }; | false",
                "var m = [ws[0]: 1]; m[ws[0]] += 1; s += match m.remove(ws[0]) { Some(n) => n, None => 0 }; | true",
                "if rows == grid() && [Event.Idle] != [] { s += 1; } print(\"${rows} ${[1: [0.5]]}\");     | false",
                "if rows == grid() && [Event.Idle] != [] { s += 1; } print(\"${rows} ${[1: [0.5]]}\");     | true",
            })
    void theEstimateCoversTheRealCodeOfCollectionOperations(String statements, boolean borrowChecks) {
        var settings = borrowChecks ? CompilerSettings.PRODUCTION.withBorrowChecks() : CompilerSettings.PRODUCTION;
        var text = STRUCT_DECLARATIONS + LOOP_DECLARATIONS + "struct Bag { items: List<i32>, n: i32 }\n"
                + "fn f(ws: List<Wide>, rows: List<List<i32>>) -> i32 {\n    var s = 0;\n"
                + "    var vs = ws;\n    var rs = rows;\n    "
                + statements
                + "\n    return s;\n}\n";
        var source = new SourceText("test.script", text);
        var bag = new DiagnosticBag(source);
        var module =
                Checker.check(Parser.parse(source, Lexer.tokenize(source, bag), bag), "test", GlobalScope.EMPTY, bag);
        assertThat(bag.hasErrors()).as("%s", bag.diagnostics()).isFalse();
        var lowered = Lowerer.lower(module, GlobalScope.EMPTY.javaClasses().structRecords(), settings);
        var function = lowered.functions().stream()
                .filter(candidate -> candidate.symbol().name().equals("f"))
                .findFirst()
                .orElseThrow();
        var result = Compiler.compile(Source.of("test.script", text), "test", GlobalScope.EMPTY, settings);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var model = ClassFile.of().parse(result.classes().getFirst().classBytes());

        assertThat(ModuleSizeCheck.estimateOf(function).shortJumpBytes())
                .isGreaterThanOrEqualTo(codeLength(model, "f"));
        assertThat(ModuleSizeCheck.estimateConstantPoolEntries(lowered, GlobalScope.EMPTY.javaClasses()))
                .isGreaterThanOrEqualTo(model.constantPool().size());
    }

    /// Each kind of lowered collection code, repeated `N` and `2N` times in a function: the estimate must cover
    /// the real code of both functions, with and without the borrow checker, and what `N` more repetitions add
    /// to the estimate must cover what they add to the real code, without exceeding it by more than half (plan
    /// amendment 85). The upper bound keeps the weights honest: a weight that drifts high shrinks the largest
    /// function a script may hold for no reason.
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "element reads         | s += rs[1][0] + vs[0].a + #;",
                "element writes        | vs[# % 2].a = s; vs[1].d = s > #;",
                "compound assignments  | rs[# % 2][0] += s;",
                "string fields         | vs[0].c = \"x#\";",
                "list growth           | rs[0].add(#); rs[1].insert(0, #);",
                "list removals         | s += rs[0].removeAt(0) + rs[0].swapRemove(#);",
                "list clears           | rs[#].clear();",
                "map stores            | scores[\"k#\"] = #; scores[\"a\"] += 1;",
                "map lookups           | s += scores[\"a\"] + match scores.get(\"x\") { Some(v) => v, None => # };",
                "map removals          | s += match scores.remove(\"k#\") { Some(v) => v, _ => 0 };",
                "map tests             | if scores.contains(\"a#\") { s += 1; }",
                "snapshot loops        | for i, w in vs { s += w.a + i + #; }",
                "hoisting loops        | for w in vs { if w.d { s += w.a + w.c.length + i32(w.b) + #; } }",
                "for var loops         | for var w in vs { w.a += #; }",
                "for var on lists      | for var r in rs { r.add(#); }",
                "nested loops          | for r in rs { for x in r { if x > # { break; } s += x; } }",
                "loops over maps       | for k, v in scores { s += v + k.length + #; }",
                "exits with locals     | for r in rs { let c = r; if c.length > # { continue; } s += c.length; }",
                "returns with locals   | if s > # { let c = rs; if c.length > 9 { return s; } }",
                "copies                | var c# = rs; c#[0].add(1); rs = c#;",
                "literals              | rs = [[#], rs[0]]; vs = [made(#), vs[0]];",
                "conversions           | s += List.filled(#, 0).length + rs[0].toArray().toList().length;",
                "equality              | if rs == [[#]] && vs[0] != made(#) { s += 1; }",
                "text forms            | print(\"${rs} ${vs.length} #\");",
                "element matches       | s += match rs.get(0) { Some(r) if r.length > # => r[0], _ => 0 };",
            })
    void theEstimateOfEachKindOfCollectionCodeIsCloseToItsRealCode(String kind, String statement) {
        for (var borrowChecks : List.of(false, true)) {
            var settings = borrowChecks ? CompilerSettings.PRODUCTION.withBorrowChecks() : CompilerSettings.PRODUCTION;
            var once = measure(repeated(statement, MEASURED_REPETITIONS), settings);
            var twice = measure(repeated(statement, 2 * MEASURED_REPETITIONS), settings);
            var estimated = twice.estimate() - once.estimate();
            var real = twice.real() - once.real();

            assertThat(once.estimate()).as("%s", kind).isGreaterThanOrEqualTo(once.real());
            assertThat(twice.estimate()).as("%s", kind).isGreaterThanOrEqualTo(twice.real());
            assertThat(estimated).as("%s", kind).isGreaterThanOrEqualTo(real);
            assertThat(estimated * MAXIMUM_RATIO_DENOMINATOR)
                    .as("%s: estimated %d, real %d", kind, estimated, real)
                    .isLessThanOrEqualTo(real * MAXIMUM_RATIO_NUMERATOR);
        }
    }

    /// Each kind of function code (milestone 6 design 2.2, 2.3), measured as
    /// [#theEstimateOfEachKindOfCollectionCodeIsCloseToItsRealCode(String, String)] measures collection code:
    /// calls through values read from each kind of place, one returning a struct through the registers, named
    /// functions and constants of function type as values, stores of function values into locals, module
    /// variables, elements and fields, and the creation of lambdas without captures, with scalar ones, with
    /// counted ones and with a struct's, each allocating, direct (a method and its calls) and scoped (an arena
    /// push and its uncounted writes); and the members that take a function (design 4.2), their function inlined
    /// or called through its value: the search loops, the two passes, the sort calls and inlined bodies.
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "value calls           | s += current(#) + handlers[0](s);",
                "struct results        | let w# = maker(#); s += w#.a;",
                "field calls           | let h# = Hook { f: twice }; s += h#.f(#);",
                "function constants    | let f# = twice; s += f#(#) + picked(s);",
                "function stores       | current = twice; handlers[0] = current; handlers.add(picked); s += #;",
                "capture-free lambdas  | current = fn(x: i32) => x * #; s += current(s);",
                "lambda creation       | current = fn(x: i32) => x + s + #; s += current(1);",
                "capturing collections | handlers[0] = fn(x: i32) => rs[0].length + vs.length + x + #;"
                        + " s += handlers[0](1);",
                "capturing structs     | let w# = made(#);"
                        + " current = fn(x: i32) => w#.a + i32(w#.b) + w#.c.length + x; s += current(1);",
                "direct lambdas        | let l# = fn(x: i32) => x + s + #; s += l#(1);",
                "direct capture-free   | let l# = fn(x: i32) => x * #; s += l#(s);",
                "direct collections    | let l# = fn() => rs[0].length + vs.length + #; s += l#();",
                "direct structs        | let w# = made(#); let l# = fn() => w#.a + i32(w#.b) + w#.c.length; s += l#();",
                "called where written  | s += (fn(x: i32) => x + s + #)(1);",
                "scoped lambdas        | s += applied(fn(x: i32) => x + s + #);",
                "scoped collections    | s += applied(fn(x: i32) => rs[0].length + vs.length + x + #);",
                "scoped structs        | let w# = made(#);"
                        + " s += applied(fn(x: i32) => w#.a + i32(w#.b) + w#.c.length + x);",
                "inlined searches      | s += match rs[0].find(fn(x) => x > s + #) { Some(v) => v, None => 0 };",
                "inlined any           | if vs.any(fn(w) => w.a > # && w.c.length > s) { s += 1; }",
                "called searches       | s += match rs[1].indexWhere(positive) { Some(i) => i, None => # };",
                "inlined removeWhere   | s += rs[# % 2].removeWhere(fn(x) => x > s);",
                "called removeWhere    | s += rs[0].removeWhere(positive) + #;",
                "inlined sortBy        | vs.sortBy(fn(w) => w.a + #);",
                "string keys           | vs.sortByDescending(fn(w) => w.c); s += #;",
                "called sortBy         | rs[# % 2].sortBy(twice);",
                "element sorts         | rs[# % 2].sort(); rs[0].sortDescending();",
                "inlined returns       | s += vs.removeWhere(fn(w) => { if w.a > # { return true; }"
                        + " for var c in cells { if c > s { return false; } } w.d });",
            })
    void theEstimateOfEachKindOfFunctionCodeIsCloseToItsRealCode(String kind, String statement) {
        theEstimateOfEachKindOfCollectionCodeIsCloseToItsRealCode(kind, statement);
    }

    /// The methods of lambdas (milestone 6 design 2.1): a prologue copying many captures of each kind, from
    /// scalars, collections and structs, then a body reading them, nested lambdas included. The estimate must
    /// cover the real code of each method (`f`, `made` and the three lambdas), with and without the borrow
    /// checker, whose capture checks guard the counted reads.
    /// Each kind of function code that crosses a boundary (milestone 6 design 5.2, 6.6, 7.2, 9.3 and 9.4),
    /// measured as [#theEstimateOfEachKindOfFunctionCodeIsCloseToItsRealCode(String, String)] measures the others,
    /// in a VM whose engine declares an event and in which a module `a` exports and publishes functions: calls of
    /// another module's functions, one returning a struct, its function taken as a value and its variable read,
    /// calls of a published function by its path and through the path's value, raises, and subscriptions of a
    /// capturing lambda and of a named function, each cancelled.
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "cross-module calls    | s += a.damage(s, #) + i32(a.make(#).x);",
                "cross-module values   | let d# = a.damage; s += d#(s, #);",
                "cross-module reads    | s += a.count; t = a.name;",
                "path calls            | s += spread(s, #);",
                "path values           | let p# = spread; s += p#(s, #);",
                "raises                | events.struck.raise(s + #);",
                "subscriptions         | events.struck.subscribe(fn(n) => print(n + s + #)).cancel();",
                "named subscriptions   | let k# = events.struck.subscribe(handled); k#.cancel(); s += #;",
            })
    void theEstimateOfEachKindOfBoundaryCodeIsCloseToItsRealCode(String kind, String statement) {
        var vm = Engine.builder().declareEvent("struck", ScriptType.I32).build().newVm(_ -> {});
        vm.load(Source.of("a.script", """
                export struct P { x: f32, y: f32, z: f32 }
                export fn damage(base: i32, bonus: i32) -> i32 { return base + bonus; }
                export fn make(n: i32) -> P { let x = f32(n); return P { x: x, y: x, z: x }; }
                export var count = 0;
                export var name = "a";
                export global fn spread(base: i32, by: i32) -> i32 { return base * by; }
                """));
        var globals = ApiAccess.factory().runtimeOf(vm).globals().scope();
        var withImport = "import a;\nfn handled(n: i32) { print(n); }\nvar t = \"\";\n";
        assertTheEstimateIsCloseToTheRealCode(kind, withImport + statement, globals);
    }

    /// Conversions of a named function and of capturing lambdas to Java interfaces (milestone 6 design 5.2): the
    /// estimate covers their real code at N and 2N repetitions, with the borrow checker on and off. It is not
    /// within three halves of it: each conversion is an argument of a Java call, whose generic weight covers the
    /// largest call and its handler and is about twice the real code of a small call (plan amendment 107).
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "named conversions     | s += Hooks.apply(twice) + #;",
                "lambda conversions    | s += Hooks.apply(fn(x) => x + s + #);",
                "collection captures   | Hooks.run(fn() => print(rs[0].length + s + #));",
            })
    void theEstimateOfEachKindOfConversionCoversItsRealCode(String kind, String statement) {
        assertTheEstimateCoversTheRealCode(kind, statement, conversionScope(), false);
    }

    /// Asserts what [#theEstimateOfEachKindOfCollectionCodeIsCloseToItsRealCode(String, String)] asserts, compiled
    /// in `globals`: the last line of `statement` is the statement repeated, and the lines before it are items
    /// put first in the module.
    private static void assertTheEstimateIsCloseToTheRealCode(String kind, String statement, GlobalScope globals) {
        assertTheEstimateCoversTheRealCode(kind, statement, globals, true);
    }

    /// Asserts that the estimate of `statement`, as
    /// [#assertTheEstimateIsCloseToTheRealCode(String, String, GlobalScope)] takes it, covers its real code at N
    /// and 2N repetitions with the borrow checker on and off, and if `close`, that the estimate of the N more
    /// repetitions is at most three halves of their real code.
    private static void assertTheEstimateCoversTheRealCode(
            String kind, String statement, GlobalScope globals, boolean close) {
        var items = statement.substring(0, statement.lastIndexOf('\n') + 1);
        var repeated = statement.substring(items.length());
        for (var borrowChecks : List.of(false, true)) {
            var settings = borrowChecks ? CompilerSettings.PRODUCTION.withBorrowChecks() : CompilerSettings.PRODUCTION;
            var once = measure(items + repeated(repeated, MEASURED_REPETITIONS), globals, settings);
            var twice = measure(items + repeated(repeated, 2 * MEASURED_REPETITIONS), globals, settings);
            var estimated = twice.estimate() - once.estimate();
            var real = twice.real() - once.real();

            assertThat(once.estimate()).as("%s", kind).isGreaterThanOrEqualTo(once.real());
            assertThat(twice.estimate()).as("%s", kind).isGreaterThanOrEqualTo(twice.real());
            assertThat(estimated).as("%s", kind).isGreaterThanOrEqualTo(real);
            if (close) {
                assertThat(estimated * MAXIMUM_RATIO_DENOMINATOR)
                        .as("%s: estimated %d, real %d", kind, estimated, real)
                        .isLessThanOrEqualTo(real * MAXIMUM_RATIO_NUMERATOR);
            }
        }
    }

    @Test
    void theEstimateCoversTheRealCodeOfLambdaMethods() {
        var text = new StringBuilder(STRUCT_DECLARATIONS);
        text.append("fn f(ws: List<Wide>, rows: List<List<i32>>) -> i32 {\n    var s = 0;\n");
        var body = new StringBuilder();
        for (var index = 0; index < MANY_LOCALS; index++) {
            text.append("    let a%d = s + %d;\n    let b%d = f32(a%d);\n".formatted(index, index, index, index));
            body.append("        t += a%d + i32(b%d);\n".formatted(index, index));
        }
        text.append("    let l = fn() -> i32 {\n        var t = 0;\n").append(body);
        text.append("        return t + ws.length + rows[0].length + made(1).a;\n    };\n");
        text.append("    let m = fn(x: i32) => fn() => x + ws[0].a + rows.length;\n");
        text.append("    return l() + m(1)();\n}\n");
        for (var settings : List.of(
                CompilerSettings.PRODUCTION,
                CompilerSettings.PRODUCTION.withBorrowChecks(),
                CompilerSettings.PRODUCTION.withMetering(true))) {
            var result =
                    Compiler.compile(Source.of("lambdas.script", text.toString()), "test", GlobalScope.EMPTY, settings);
            assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
            assertThat(checkFunctionsOf("lambdas.script", text.toString(), settings))
                    .isEqualTo(5);
        }
    }

    /// Locals beyond what a one-byte index reaches: a function whose block holds them all is estimated with
    /// wide local accesses, and one whose blocks free their slots again with narrow ones. The estimate must
    /// cover the real code of both.
    @ParameterizedTest
    @ValueSource(strings = {"let v# = s + #; s += v#;", "if s > # { let v = s; s += v; }"})
    void theEstimateCoversTheRealCodeOfManyLocals(String statement) {
        var measure = measure(repeated(statement, MANY_LOCALS), CompilerSettings.PRODUCTION);

        assertThat(measure.estimate()).isGreaterThanOrEqualTo(measure.real());
    }

    /// Every function of the script suite that compiles without an engine but the events [#SUITE_SCOPE] declares,
    /// with and without the borrow checker, and metered: the estimate the check weighs it by, with the `return`
    /// that may end it, must cover its real code (plan amendment 85), a declared handler's too.
    @Test
    void theEstimateCoversTheRealCodeOfEveryFunctionOfTheScriptSuite() throws IOException {
        var root = Path.of(Objects.requireNonNull(System.getProperty("script.suite.root")));
        List<Path> files;
        try (var walk = Files.walk(root)) {
            files = walk.filter(path -> path.toString().endsWith(".script"))
                    .sorted()
                    .toList();
        }
        var checked = 0;
        for (var file : files) {
            var text = Files.readString(file);
            for (var settings : List.of(CompilerSettings.PRODUCTION, CompilerSettings.PRODUCTION.withBorrowChecks())) {
                checked += checkFunctionsOf(file.toString(), text, settings);
            }
        }

        assertThat(checked).isGreaterThan(MINIMUM_SUITE_FUNCTIONS);
    }

    /// Checks the estimate of each function of `text` against its real code; returns how many it checked, none
    /// if the module does not compile in [#SUITE_SCOPE].
    private static int checkFunctionsOf(String name, String text, CompilerSettings settings) {
        var source = new SourceText(name, text);
        var bag = new DiagnosticBag(source);
        var module = Checker.check(Parser.parse(source, Lexer.tokenize(source, bag), bag), "test", SUITE_SCOPE, bag);
        var result = Compiler.compile(Source.of(name, text), "test", SUITE_SCOPE, settings);
        if (bag.hasErrors() || result.hasErrors()) {
            return 0;
        }
        var lowered = Lowerer.lower(module, SUITE_SCOPE.javaClasses().structRecords(), settings);
        var checked = 0;
        for (var function : lowered.functions()) {
            var methodName = FunctionEmitter.methodNameOf(function.symbol());
            for (var compiled : result.classes()) {
                for (var method : ClassFile.of().parse(compiled.classBytes()).methods()) {
                    if (method.methodName().equalsString(methodName)) {
                        var real = method.findAttribute(Attributes.code())
                                .orElseThrow()
                                .codeLength();
                        var estimate = ModuleSizeCheck.estimateOf(function, settings.metered())
                                .shortJumpBytes();
                        assertThat(estimate + CodeSizeEstimate.RETURN_BYTES)
                                .as("%s %s", name, methodName)
                                .isGreaterThanOrEqualTo(real);
                        checked++;
                    }
                }
            }
        }
        return checked;
    }
    /// Returns a module whose function `f` repeats `statement`, `#` replaced by the repetition's number.
    private static String repeated(String statement, int repetitions) {
        var text = new StringBuilder(STRUCT_DECLARATIONS + LOOP_DECLARATIONS);
        text.append("var scores = [\"a\": 1];\n")
                .append("fn f(ws: List<Wide>, rows: List<List<i32>>) -> i32 {\n")
                .append("    var s = 0;\n    var vs = ws;\n    var rs = rows;\n");
        for (var index = 0; index < repetitions; index++) {
            text.append("    ")
                    .append(statement.replace("#", Integer.toString(index)))
                    .append('\n');
        }
        return text.append("    return s;\n}\n").toString();
    }

    /// Returns the estimate and the real size of the code of the function `f` of `text`.
    private static Measure measure(String text, CompilerSettings settings) {
        return measure(text, GlobalScope.EMPTY, settings);
    }

    /// Returns the estimate and the real size of the code of the function `f` of `text`, compiled in `globals`.
    private static Measure measure(String text, GlobalScope globals, CompilerSettings settings) {
        var source = new SourceText("test.script", text);
        var bag = new DiagnosticBag(source);
        var module = Checker.check(Parser.parse(source, Lexer.tokenize(source, bag), bag), "test", globals, bag);
        assertThat(bag.hasErrors()).as("%s", bag.diagnostics()).isFalse();
        var lowered = Lowerer.lower(module, globals.javaClasses().structRecords(), settings);
        var function = lowered.functions().stream()
                .filter(candidate -> candidate.symbol().name().equals("f"))
                .findFirst()
                .orElseThrow();
        var result = Compiler.compile(Source.of("test.script", text), "test", globals, settings);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var model = ClassFile.of().parse(result.classes().getFirst().classBytes());
        return new Measure(ModuleSizeCheck.estimateOf(function).shortJumpBytes(), codeLength(model, "f"));
    }

    /// Each module variable adds an initialiser method and a linkage constant to the class: the estimate must still
    /// cover the real constant pool.
    @Test
    void theEstimateCoversTheConstantPoolOfManyModuleVariables() {
        var text = new StringBuilder();
        for (var index = 0; index < 2_000; index++) {
            text.append("var v").append(index).append(" = ").append(index * 7).append(";\n");
        }
        for (var index = 0; index < 2_000; index++) {
            text.append("v").append(index).append(" += 1;\n");
        }

        var result = Compiler.compile(Source.of("test.script", text.toString()), "test", GlobalScope.EMPTY);
        assertThat(result.hasErrors()).isFalse();
        var model = ClassFile.of().parse(result.classes().getFirst().classBytes());

        assertThat(estimate(text.toString(), GlobalScope.EMPTY))
                .isGreaterThanOrEqualTo(model.constantPool().size());
    }

    /// Each host function called adds a call site, its bootstrap method and its type to the class: the estimate must
    /// still cover the real constant pool, with a distinct method type per function.
    @Test
    void theEstimateCoversTheConstantPoolOfManyHostFunctions() {
        var globals = new GlobalState();
        var types = List.of(BuiltinType.I32, BuiltinType.F32, BuiltinType.BOOL, BuiltinType.STRING);
        var text = new StringBuilder();
        for (var index = 0; index < 256; index++) {
            var parameters = new ArrayList<Type>();
            var arguments = new ArrayList<String>();
            for (var bit = 0; bit < 4; bit++) {
                var type = types.get((index >> (2 * bit)) & 3);
                parameters.add(type);
                arguments.add(literalOf(type));
            }
            var signature = new FunctionSignature(parameters, BuiltinType.UNIT);
            var path = "host" + (index % 16) + ".f" + index;
            globals.defineFunction(path, signature, MethodHandles.empty(signature.methodType()));
            text.append(path).append('(').append(String.join(", ", arguments)).append(");\n");
        }

        var result = Compiler.compile(Source.of("test.script", text.toString()), "test", globals.scope());
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var model = ClassFile.of().parse(result.classes().getFirst().classBytes());

        assertThat(estimate(text.toString(), globals.scope()))
                .isGreaterThanOrEqualTo(model.constantPool().size());
    }

    /// Each event a module raises adds a call site of its own, as a host function does, and each handler a
    /// method and a linkage entry (milestone 6 design 9.2, 9.4): the estimate must still cover the real
    /// constant pool and code, with a distinct method type per event.
    @Test
    void theEstimateCoversTheRealCodeAndConstantPoolOfRaisesAndHandlers() {
        var types = List.of(ScriptType.I32, ScriptType.F32, ScriptType.BOOL, ScriptType.STRING);
        var builtins = List.of(BuiltinType.I32, BuiltinType.F32, BuiltinType.BOOL, BuiltinType.STRING);
        var builder = Engine.builder().mapRecord(RecordFixtures.Mark.class, "vec3");
        var text = new StringBuilder();
        for (var index = 0; index < 64; index++) {
            var parameterTypes = new ArrayList<ScriptType>();
            var parameters = new ArrayList<String>();
            var arguments = new ArrayList<String>();
            for (var bit = 0; bit < 3; bit++) {
                var kind = (index >> (2 * bit)) & 3;
                parameterTypes.add(types.get(kind));
                parameters.add("p" + bit);
                arguments.add(literalOf(builtins.get(kind)));
            }
            parameterTypes.add(ScriptType.of(RecordFixtures.Mark.class));
            parameters.add("at");
            arguments.add("vec3(1.0, 2.0, 3.0)");
            var path = "e" + (index % 8) + ".raised" + index;
            builder.declareEvent(path, parameterTypes.toArray(ScriptType[]::new));
            text.append("on ")
                    .append(path)
                    .append('(')
                    .append(String.join(", ", parameters))
                    .append(") { print(\"${at.x}\"); }\n");
            text.append("events.")
                    .append(path)
                    .append(".raise(")
                    .append(String.join(", ", arguments))
                    .append(");\n");
        }
        var globals = ApiAccess.factory()
                .runtimeOf(builder.build().newVm(_ -> {}))
                .globals()
                .scope();
        var estimatedBytes = lower(text.toString(), globals).statements().stream()
                .mapToInt(ModuleSizeCheck::estimateBytes)
                .sum();

        assertThat(estimate(text.toString(), globals))
                .isGreaterThanOrEqualTo(constantPoolSize(text.toString(), globals));
        assertThat(estimatedBytes).isGreaterThanOrEqualTo(initializerCodeLength(text.toString(), globals));
    }

    /// Each event a module subscribes to adds a linkage constant, its installation's subscriber, and each
    /// subscription and cancellation a call (milestone 6 design 9.3): the estimate must still cover the real
    /// constant pool and code, of handlers that are lambdas of distinct types, and of one named function
    /// subscribed to many events, whose subscribers then make most of the pool.
    @Test
    void theEstimateCoversTheRealCodeAndConstantPoolOfSubscriptionsAndCancellations() {
        var types = List.of(ScriptType.I32, ScriptType.F32, ScriptType.BOOL, ScriptType.STRING);
        var builder = Engine.builder();
        var lambdas = new StringBuilder();
        var named = new StringBuilder("fn handle() {}\n");
        for (var index = 0; index < 64; index++) {
            var parameterTypes = new ArrayList<ScriptType>();
            var parameters = new ArrayList<String>();
            for (var bit = 0; bit < 3; bit++) {
                parameterTypes.add(types.get((index >> (2 * bit)) & 3));
                parameters.add("p" + bit);
            }
            var path = "e" + (index % 8) + ".subscribed" + index;
            builder.declareEvent(path, parameterTypes.toArray(ScriptType[]::new));
            lambdas.append("let s")
                    .append(index)
                    .append(" = events.")
                    .append(path)
                    .append(".subscribe(fn(")
                    .append(String.join(", ", parameters))
                    .append(") => print(\"${p0}\"));\n");
            lambdas.append("s").append(index).append(".cancel();\n");
        }
        for (var index = 0; index < 256; index++) {
            var path = "plain" + (index % 8) + ".subscribed" + index;
            builder.declareEvent(path);
            named.append("events.").append(path).append(".subscribe(handle).cancel();\n");
        }
        var globals = ApiAccess.factory()
                .runtimeOf(builder.build().newVm(_ -> {}))
                .globals()
                .scope();

        for (var text : List.of(lambdas.toString(), named.toString())) {
            var estimatedBytes = lower(text, globals).statements().stream()
                    .mapToInt(ModuleSizeCheck::estimateBytes)
                    .sum();
            assertThat(estimate(text, globals)).isGreaterThanOrEqualTo(constantPoolSize(text, globals));
            assertThat(estimatedBytes).isGreaterThanOrEqualTo(initializerCodeLength(text, globals));
        }
    }

    /// Each function of another module the code calls adds a script call site of its own, an `invokedynamic` with
    /// its type, and each variable of another module it reads a linkage constant (milestone 6 design 6.6): the
    /// estimate must still cover the real constant pool, with a distinct method type per function.
    @Test
    void theEstimateCoversTheConstantPoolOfCrossModuleCallsAndReads() {
        var types = List.of(BuiltinType.I32, BuiltinType.F32, BuiltinType.BOOL, BuiltinType.STRING);
        var exporter = new StringBuilder();
        var importer = new StringBuilder("import a;\n");
        for (var index = 0; index < 256; index++) {
            var parameters = new ArrayList<String>();
            var arguments = new ArrayList<String>();
            for (var bit = 0; bit < 4; bit++) {
                var type = types.get((index >> (2 * bit)) & 3);
                parameters.add("p" + bit + ": " + type.displayName());
                arguments.add(literalOf(type));
            }
            exporter.append("export fn call")
                    .append(index)
                    .append('(')
                    .append(String.join(", ", parameters))
                    .append(") -> i32 { return ")
                    .append(index)
                    .append("; }\n");
            exporter.append("export var v")
                    .append(index)
                    .append(" = ")
                    .append(index)
                    .append(";\n");
            importer.append("print(a.call")
                    .append(index)
                    .append('(')
                    .append(String.join(", ", arguments))
                    .append(") + a.v")
                    .append(index)
                    .append(");\n");
        }
        var globals = scopeWithModule("a", exporter.toString());

        assertThat(estimate(importer.toString(), globals))
                .isGreaterThanOrEqualTo(constantPoolSize(importer.toString(), globals));
    }

    /// A call of another module's function through its script call site, with compound arguments and result, and
    /// reads of its variables, compound or not (milestone 6 design 6.6): the estimate must still cover their real
    /// code.
    @Test
    void theEstimateCoversTheRealCodeOfCrossModuleCallsAndReads() {
        var globals = scopeWithModule("a", """
                export struct P { x: f32, y: f32, z: f32 }
                export fn make(x: f32) -> P { return P { x: x, y: x, z: x }; }
                export fn length(p: P) -> f32 { return p.x + p.y + p.z; }
                export var origin = P { x: 1.0, y: 2.0, z: 3.0 };
                export var count = 0;
                """);
        var text = "import a;\nprint(a.length(a.make(a.origin.x + f32(a.count))) + a.length(a.origin));";
        var statement = lower(text, globals).statements().getFirst();

        assertThat(ModuleSizeCheck.estimateBytes(statement))
                .isGreaterThanOrEqualTo(initializerCodeLength(text, globals));
    }

    /// Calls of functions another module published, through their paths' call sites, and the VM's values of the
    /// paths, linkage constants (milestone 6 design 1.4, 7.2), with compound arguments and results, and reads of
    /// published variables: the estimate must still cover their real code and constant pool.
    @Test
    void theEstimateCoversTheRealCodeAndConstantPoolOfPathValuesAndPathCalls() {
        var globals = scopeWithModule("a", """
                export global struct P { x: f32, y: f32, z: f32 }
                export global fn make(x: f32) -> P { return P { x: x, y: x, z: x }; }
                export global fn length(p: P) -> f32 { return p.x + p.y + p.z; }
                export global var count = 0;
                """);
        var text = """
                let measure = length;
                let build = make;
                print(length(make(f32(count))) + measure(build(1.0)) + measure(make(2.0)));
                """;
        var estimatedBytes = lower(text, globals).statements().stream()
                .mapToInt(ModuleSizeCheck::estimateBytes)
                .sum();

        assertThat(estimate(text, globals)).isGreaterThanOrEqualTo(constantPoolSize(text, globals));
        assertThat(estimatedBytes).isGreaterThanOrEqualTo(initializerCodeLength(text, globals));
    }

    /// A path value adds one linkage constant, as a function constant does (milestone 6 design 2.1): what taking
    /// a published function as a value and calling the value add to the estimate, compared with a module that
    /// already calls it and a value of its type, must cover what they add to the real constant pool.
    @Test
    void aPathValueCountsItsLinkageConstant() {
        var globals = scopeWithModule("a", "export global fn twice(x: i32) -> i32 { return x * 2; }");
        var calling = "fn own(x: i32) -> i32 { return x; }\nlet g = own;\nprint(g(1) + twice(1));\n";
        var taking = calling + "let f = twice;\nprint(f(2));\n";

        var estimated = estimate(taking, globals) - estimate(calling, globals);
        var real = constantPoolSize(taking, globals) - constantPoolSize(calling, globals);

        assertThat(estimated).as("estimated %d, real %d", estimated, real).isGreaterThanOrEqualTo(real);
    }

    /// A module variable of a Java or nullable type is read with a cast to its class (milestone 3 design 7.3), which
    /// adds the class to the constant pool: the estimate must still cover it, for each class.
    @Test
    void theEstimateCoversTheConstantPoolOfModuleVariablesOfJavaTypes() {
        var definitions = new EngineDefinitions.Builder();
        var classes = List.of(TypeFixtures.NAMED, TypeFixtures.ENTITY, TypeFixtures.HERO, TypeFixtures.VILLAIN);
        classes.forEach(definitions::declareClass);
        var globals = new GlobalState(definitions.build()).scope();
        var text = new StringBuilder("var text: string? = null;\nprint(text == null);\n");
        for (var declaredClass : classes) {
            var name = declaredClass.scriptName().toLowerCase(Locale.ROOT);
            text.append("var ")
                    .append(name)
                    .append(": ")
                    .append(declaredClass.scriptName())
                    .append("? = null;\n");
            text.append("print(").append(name).append(" == null);\n");
        }

        var result = Compiler.compile(Source.of("test.script", text.toString()), "test", globals);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var model = ClassFile.of().parse(result.classes().getFirst().classBytes());

        assertThat(estimate(text.toString(), globals))
                .isGreaterThanOrEqualTo(model.constantPool().size());
    }

    /// The uses of Java members with the largest code (milestone 3 design 7.7): a call through an interface, a
    /// constructor, a result cast to the class scripts see and checked, a discarded `long`. The estimate must still
    /// cover the real code of each.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "{ let b = new Box(1); print(b.secret().grow(2).label().length + Shape.square(b.size).area()); }",
                "{ let s = Shape.square(2); print(s.area() + s.area() + s.area() + Box.MAX); }",
                "{ let b = new Box(new Box(new Box(1).size).size); b.big(); b.secret().touch(); }"
            })
    void theEstimateCoversTheRealCodeOfJavaCalls(String text) {
        var globals = MemberFixtures.scope();
        var statement = lower(text, globals).statements().getFirst();

        assertThat(ModuleSizeCheck.estimateBytes(statement))
                .isGreaterThanOrEqualTo(initializerCodeLength(text, globals));
    }

    /// Stores in Java fields (milestone 3 design 4.1): a compound one through a chain, whose receiver lowering keeps in
    /// a hidden variable, a static one and a plain one. The estimate must still cover the real code of each.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "{ let c = new Crate(1); c.contents.size += c.contents.size * c.size; c.size = Box.count; }",
                "{ Box.count -= Box.MAX; Box.count = Box.count + 1; }",
                "{ let c = new Crate(1); c.size = if c.size > 0 { c.grow(2).size } else { 0 }; c.contents.size /= 2; }"
            })
    void theEstimateCoversTheRealCodeOfJavaFieldStores(String text) {
        var globals = MemberFixtures.scope();
        var statement = lower(text, globals).statements().getFirst();

        assertThat(ModuleSizeCheck.estimateBytes(statement))
                .isGreaterThanOrEqualTo(initializerCodeLength(text, globals));
    }

    /// `if let` arms (milestone 3 design 4.6), as statements and as values, in chains with plain arms: the estimate
    /// must still cover their real code.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "{ let s: string? = null; if let t = s { print(t); } else if let _ = s { } else if let u = s { } }",
                "{ let s: string? = null; print(1 + if let t = s { t.length } else if s == null { 2 } else { 3 }); }",
                "{ let b = new Box(1); if let l = b.maybeLabel() { print(l); } else if let m = b.maybeLabel() { } }"
            })
    void theEstimateCoversTheRealCodeOfIfLet(String text) {
        var globals = MemberFixtures.scope();
        var statement = lower(text, globals).statements().getFirst();

        assertThat(ModuleSizeCheck.estimateBytes(statement))
                .isGreaterThanOrEqualTo(initializerCodeLength(text, globals));
    }

    /// Each variable an `if let` binds is described in the `LocalVariableTable`: the estimate must still cover the
    /// real constant pool, with bindings of distinct names in statements and values.
    @Test
    void theEstimateCoversTheConstantPoolOfIfLetBindings() {
        var globals = MemberFixtures.scope();
        var text = new StringBuilder("let box = new Box(1);\nlet maybe: string? = null;\n");
        for (var index = 0; index < 20; index++) {
            text.append("if let text")
                    .append(index)
                    .append(" = maybe { } else if let label")
                    .append(index);
            text.append(" = box.maybeLabel() { }\n");
            text.append("print(if let value")
                    .append(index)
                    .append(" = maybe { value")
                    .append(index);
            text.append(".length } else { 0 });\n");
        }

        var result = Compiler.compile(Source.of("test.script", text.toString()), "test", globals);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var model = ClassFile.of().parse(result.classes().getFirst().classBytes());

        assertThat(estimate(text.toString(), globals))
                .isGreaterThanOrEqualTo(model.constantPool().size());
    }

    /// `if let` over calls that map exceptions to results (milestone 3 design 7.5), as statements and as values, in
    /// chains: `Ok` and `Err` with bindings of a class, of a declared error and of a `string` error, `_`, a method
    /// without a result and a constructor. The estimate must still cover their real code.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "{ if let Ok(l) = new Lookup(1) { if let Err(e) = l.find(1) { print(e.code()); } "
                        + "else if let Err(m) = l.parse(\"x\") { print(m); } } }",
                "{ if let Ok(l) = new Lookup(1) { let n = if let Ok(b) = l.find(2) { b.size } "
                        + "else if let Ok(_) = l.check(1) { 1 } else if let Err(_) = l.pick(\"a\") { 2 } else { 0 }; "
                        + "print(n); } }",
                "{ if let Ok(l) = new Lookup(1) { if let Ok(p) = l.pick(\"a\") { print(p); } } else { print(0); } }"
            })
    void theEstimateCoversTheRealCodeOfIfLetOverResults(String text) {
        var globals = MemberFixtures.mappingScope();
        var statement = lower(text, globals).statements().getFirst();

        assertThat(ModuleSizeCheck.estimateBytes(statement))
                .isGreaterThanOrEqualTo(initializerCodeLength(text, globals));
    }

    /// Each mapped member an `if let` matches has a linkage constant, and each declared error a cast: the estimate
    /// must still cover the real constant pool, with bindings of distinct names.
    @Test
    void theEstimateCoversTheConstantPoolOfIfLetOverResults() {
        var globals = MemberFixtures.mappingScope();
        var text = new StringBuilder("fn f(lookup: Lookup) {\n");
        for (var index = 0; index < 20; index++) {
            text.append("    if let Ok(box")
                    .append(index)
                    .append(") = lookup.find(")
                    .append(index);
            text.append(") { } else if let Err(error").append(index).append(") = lookup.parse(\"x\") { }\n");
            text.append("    if let Err(failure")
                    .append(index)
                    .append(") = lookup.find(")
                    .append(index);
            text.append(") { } else if let Ok(_) = lookup.check(1) { }\n");
            text.append("    if let Ok(made")
                    .append(index)
                    .append(") = new Lookup(")
                    .append(index);
            text.append(") { } else if let Ok(name").append(index).append(") = lookup.pick(\"a\") { }\n");
        }
        text.append("}\n");

        var result = Compiler.compile(Source.of("test.script", text.toString()), "test", globals);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var model = ClassFile.of().parse(result.classes().getFirst().classBytes());

        assertThat(estimate(text.toString(), globals))
                .isGreaterThanOrEqualTo(model.constantPool().size());
    }

    /// A field stored is a member referenced, which the estimate counts with its owner (plan amendment 25), even
    /// when nothing reads it.
    @Test
    void aFieldStoreCountsItsMemberInTheConstantPool() {
        var globals = MemberFixtures.scope();
        var withoutStore = estimate("let x = 1;", globals);

        var withStore = estimate("let x = 1; Box.count = x;", globals);

        assertThat(withStore - withoutStore).isGreaterThanOrEqualTo(ENTRIES_OF_A_MEMBER_AND_ITS_OWNER);
    }

    /// The stack map frames name the class of every reference-typed parameter and local in scope at a branch, even
    /// if no instruction casts to it: the estimate must still cover the real constant pool, with many such classes.
    @Test
    void theEstimateCoversTheConstantPoolOfClassesOnlyInFramesAndDescriptors() throws ClassNotFoundException {
        var classNames = List.of(
                "java.util.ArrayList",
                "java.util.LinkedList",
                "java.util.HashMap",
                "java.util.TreeMap",
                "java.util.LinkedHashMap",
                "java.util.HashSet",
                "java.util.TreeSet",
                "java.util.LinkedHashSet",
                "java.util.ArrayDeque",
                "java.util.PriorityQueue",
                "java.util.BitSet",
                "java.util.StringJoiner",
                "java.util.Random",
                "java.util.Locale",
                "java.util.UUID",
                "java.util.Vector",
                "java.util.Stack",
                "java.util.Hashtable",
                "java.util.IdentityHashMap",
                "java.util.WeakHashMap",
                "java.util.Date",
                "java.util.Currency",
                "java.util.Timer",
                "java.lang.StringBuilder",
                "java.lang.StringBuffer",
                "java.time.LocalDate",
                "java.time.LocalTime",
                "java.time.Duration",
                "java.time.Instant",
                "java.time.Period",
                "java.util.concurrent.ConcurrentHashMap",
                "java.util.concurrent.CopyOnWriteArrayList",
                "java.util.concurrent.LinkedBlockingQueue",
                "java.util.concurrent.ArrayBlockingQueue",
                "java.util.concurrent.Semaphore",
                "java.util.concurrent.CountDownLatch",
                "java.util.concurrent.atomic.AtomicInteger",
                "java.util.concurrent.atomic.AtomicLong",
                "java.util.concurrent.atomic.AtomicBoolean",
                "java.util.concurrent.atomic.LongAdder",
                "java.util.Optional",
                "java.util.OptionalInt",
                "java.util.OptionalDouble",
                "java.util.Properties",
                "java.util.Formatter",
                "java.util.Scanner",
                "java.util.EventObject",
                "java.util.GregorianCalendar",
                "java.util.SimpleTimeZone",
                "java.util.StringTokenizer",
                "java.util.IntSummaryStatistics",
                "java.util.LongSummaryStatistics",
                "java.util.DoubleSummaryStatistics",
                "java.time.LocalDateTime",
                "java.time.ZonedDateTime",
                "java.time.Year",
                "java.time.YearMonth",
                "java.time.MonthDay",
                "java.time.OffsetDateTime",
                "java.time.ZoneOffset",
                "java.util.concurrent.Phaser",
                "java.util.concurrent.CyclicBarrier",
                "java.util.concurrent.Exchanger",
                "java.util.concurrent.atomic.DoubleAdder",
                "java.util.HexFormat",
                "java.util.zip.CRC32",
                "java.util.zip.Adler32",
                "java.util.zip.Deflater",
                "java.util.zip.Inflater",
                "java.text.DecimalFormat",
                "java.text.SimpleDateFormat",
                "java.text.ChoiceFormat",
                "java.text.Collator",
                "java.math.BigInteger");
        var classes = new ArrayList<Class<?>>();
        for (var className : classNames) {
            classes.add(Class.forName(className));
        }
        var globals = TypeFixtures.scopeDeclaring(classes.stream()
                .map(type -> new DeclaredClass(type, type.getSimpleName()))
                .toArray(DeclaredClass[]::new));
        // One function, whose frame at the end of the `if` holds every parameter and local.
        var half = classes.size() / 2;
        var parameters = new ArrayList<String>();
        var locals = new StringBuilder();
        for (var index = 0; index < half; index++) {
            parameters.add("p" + index + ": " + classes.get(index).getSimpleName());
            locals.append("    let l")
                    .append(index)
                    .append(": ")
                    .append(classes.get(half + index).getSimpleName())
                    .append("? = null;\n");
        }
        var text =
                "fn check(" + String.join(", ", parameters) + ") {\n" + locals + "    if l0 == null { print(1); }\n}\n";

        var result = Compiler.compile(Source.of("test.script", text), "test", globals);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var model = ClassFile.of().parse(result.classes().getFirst().classBytes());

        assertThat(estimate(text, globals))
                .isGreaterThanOrEqualTo(model.constantPool().size());
    }

    /// Where two paths meet, a stack map frame names the least upper bound of a local's classes on the two paths in
    /// the restricted hierarchy: a declared class that no parameter, local or expression of the script has, as
    /// `AbstractList` for a `List` local holding an `ArrayList` or a `Vector`. The estimate must still cover it:
    /// declaring those classes, which the script never names, adds to the estimate at least what it adds to the
    /// real constant pool.
    @Test
    void theEstimateCoversTheClassesThatFramesNameWherePathsMeet() throws ClassNotFoundException {
        // Each row: two sibling classes, their nearest common superclass, which the script never names, and the
        // type of the local that holds one or the other.
        var rows = List.of(
                List.of("java.util.ArrayList", "java.util.Vector", "java.util.AbstractList", "java.util.List"),
                List.of("java.util.HashMap", "java.util.TreeMap", "java.util.AbstractMap", "java.util.Map"),
                List.of("java.util.HashSet", "java.util.TreeSet", "java.util.AbstractSet", "java.util.Set"),
                List.of(
                        "java.util.ArrayDeque",
                        "java.util.PriorityQueue",
                        "java.util.AbstractCollection",
                        "java.util.Collection"),
                List.of(
                        "java.util.concurrent.ConcurrentLinkedQueue", "java.util.concurrent.LinkedBlockingQueue",
                        "java.util.AbstractQueue", "java.util.Queue"),
                List.of("java.math.BigInteger", "java.math.BigDecimal", "java.lang.Number", "java.io.Serializable"),
                List.of(
                        "java.lang.IllegalArgumentException", "java.lang.IllegalStateException",
                        "java.lang.RuntimeException", "java.io.Serializable"),
                List.of(
                        "java.lang.ArrayIndexOutOfBoundsException", "java.lang.StringIndexOutOfBoundsException",
                        "java.lang.IndexOutOfBoundsException", "java.io.Serializable"),
                List.of(
                        "java.util.UnknownFormatConversionException", "java.util.DuplicateFormatFlagsException",
                        "java.util.IllegalFormatException", "java.io.Serializable"),
                List.of(
                        "java.time.format.DateTimeParseException",
                        "java.time.temporal.UnsupportedTemporalTypeException",
                        "java.time.DateTimeException",
                        "java.io.Serializable"),
                List.of(
                        "java.io.FileNotFoundException",
                        "java.io.EOFException",
                        "java.io.IOException",
                        "java.io.Serializable"),
                List.of(
                        "java.nio.charset.MalformedInputException", "java.nio.charset.UnmappableCharacterException",
                        "java.nio.charset.CharacterCodingException", "java.io.Serializable"),
                List.of(
                        "java.io.InvalidClassException", "java.io.NotSerializableException",
                        "java.io.ObjectStreamException", "java.io.Serializable"),
                List.of(
                        "java.io.ByteArrayInputStream",
                        "java.io.SequenceInputStream",
                        "java.io.InputStream",
                        "java.io.Closeable"),
                List.of(
                        "java.io.DataInputStream",
                        "java.io.BufferedInputStream",
                        "java.io.FilterInputStream",
                        "java.io.Closeable"),
                List.of(
                        "java.io.ByteArrayOutputStream",
                        "java.io.PipedOutputStream",
                        "java.io.OutputStream",
                        "java.io.Flushable"),
                List.of(
                        "java.io.DataOutputStream",
                        "java.io.BufferedOutputStream",
                        "java.io.FilterOutputStream",
                        "java.io.Flushable"),
                List.of("java.io.StringReader", "java.io.CharArrayReader", "java.io.Reader", "java.lang.Readable"),
                List.of("java.io.StringWriter", "java.io.CharArrayWriter", "java.io.Writer", "java.lang.Appendable"),
                List.of(
                        "java.text.DecimalFormat",
                        "java.text.ChoiceFormat",
                        "java.text.NumberFormat",
                        "java.lang.Cloneable"),
                List.of(
                        "java.text.SimpleDateFormat",
                        "java.text.DecimalFormat",
                        "java.text.Format",
                        "java.lang.Cloneable"));
        var classes = new LinkedHashSet<Class<?>>();
        var unnamedClasses = new LinkedHashSet<Class<?>>();
        for (var row : rows) {
            for (var className : row) {
                classes.add(Class.forName(className));
            }
            unnamedClasses.add(Class.forName(row.get(2)));
        }
        var withoutUnnamed = new LinkedHashSet<>(classes);
        withoutUnnamed.removeAll(unnamedClasses);
        var globals = scopeDeclaring(classes);
        var globalsWithoutUnnamed = scopeDeclaring(withoutUnnamed);
        var parameters = new ArrayList<String>();
        var locals = new StringBuilder();
        var assignments = new StringBuilder();
        for (var index = 0; index < rows.size(); index++) {
            var row = rows.get(index);
            parameters.add("a" + index + ": " + scriptName(row.get(0)));
            parameters.add("b" + index + ": " + scriptName(row.get(1)));
            locals.append("    var x%d: %s = a%d;\n".formatted(index, scriptName(row.get(3)), index));
            assignments.append("        x%d = b%d;\n".formatted(index, index));
        }
        var text = "fn check(c: bool, " + String.join(", ", parameters) + ") {\n" + locals + "    if c {\n"
                + assignments + "    }\n    print(1);\n}\n";

        var model = compile(text, globals);
        var modelWithoutUnnamed = compile(text, globalsWithoutUnnamed);
        var classEntries = new ArrayList<String>();
        for (var entry : model.constantPool()) {
            if (entry instanceof ClassEntry classEntry) {
                classEntries.add(classEntry.asInternalName());
            }
        }
        var addedEntries =
                model.constantPool().size() - modelWithoutUnnamed.constantPool().size();

        assertThat(classEntries).contains("java/util/AbstractList", "java/text/Format");
        assertThat(addedEntries).isPositive();
        assertThat(estimate(text, globals) - estimate(text, globalsWithoutUnnamed))
                .isGreaterThanOrEqualTo(addedEntries);
        assertThat(estimate(text, globals))
                .isGreaterThanOrEqualTo(model.constantPool().size());
    }

    private static GlobalScope scopeDeclaring(Collection<Class<?>> classes) {
        return TypeFixtures.scopeDeclaring(classes.stream()
                .map(type -> new DeclaredClass(type, scriptName(type.getName())))
                .toArray(DeclaredClass[]::new));
    }

    private static ClassModel compile(String text, GlobalScope globals) {
        var result = Compiler.compile(Source.of("test.script", text), "test", globals);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        return ClassFile.of().parse(result.classes().getFirst().classBytes());
    }

    /// Returns the name scripts use for the class `className`: its simple name after a `J`, which no built-in name
    /// has.
    private static String scriptName(String className) {
        return "J" + className.substring(className.lastIndexOf('.') + 1);
    }

    /// Each Java member referenced adds its reference, its name and type and its owner to the class, and each result
    /// seen as another class adds that class: the estimate must still cover the real constant pool.
    @Test
    void theEstimateCoversTheConstantPoolOfJavaMembers() {
        var globals = MemberFixtures.scope();
        var text = """
                let crate = new Crate(1);
                let box = new Box(2);
                crate.touch();
                box.secret().touch();
                print(box.grow(1).area() + Box.of(3).size + Box.MAX + Shape.square(2).area() + crate.area());
                print(box.label() + crate.label());
                box.big();
                let maybe = box.maybeLabel();
                """;

        var result = Compiler.compile(Source.of("test.script", text), "test", globals);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var model = ClassFile.of().parse(result.classes().getFirst().classBytes());

        assertThat(estimate(text, globals))
                .isGreaterThanOrEqualTo(model.constantPool().size());
    }

    /// Conversions of functions to host functional interfaces (milestone 6 design 5.2): a named function and
    /// lambdas, capturing and not, to five interfaces, one of them twice. Each conversion loads its interface's
    /// converter, a linkage constant, calls `toJava` and casts to the interface: the estimate must still cover
    /// the real constant pool and the real code of the initialiser.
    @Test
    void theEstimateCoversTheRealCodeAndConstantPoolOfConversions() {
        var globals = conversionScope();
        var text = """
                fn twice(x: i32) -> i32 { return x * 2; }
                let items = [1, 2];
                print(Hooks.apply(twice) + Hooks.apply(fn(x) => x + items.length));
                Hooks.run(fn() => print(items.length));
                print(Hooks.test(fn(x) => x > 1) && Hooks.get(fn() => 3) > 0);
                print(Hooks.combine(fn(a, b) => a + b + items[0]));
                """;

        var estimatedBytes = lower(text, globals).statements().stream()
                .mapToInt(ModuleSizeCheck::estimateBytes)
                .sum();

        assertThat(estimate(text, globals)).isGreaterThanOrEqualTo(constantPoolSize(text, globals));
        assertThat(estimatedBytes).isGreaterThanOrEqualTo(initializerCodeLength(text, globals));
    }

    /// A conversion adds its converter's linkage constant, `toJava` and the interface's class (milestone 6 design
    /// 5.2): what a call passing a function adds to the estimate, compared with a call of the same class passing a
    /// `bool`, must cover what it adds to the real constant pool, but the type of the first converter, which every
    /// converter shares and the fixed entries cover.
    @Test
    void aConversionCountsItsConverterInTheConstantPool() {
        var globals = conversionScope();
        var base = "fn twice(x: i32) -> i32 { return x * 2; }\nlet f = twice;\n";
        var passingAnInteger = base + "print(Hooks.count(true));\n";
        var passingAFunction = base + "print(Hooks.apply(twice));\n";

        var estimated = estimate(passingAFunction, globals) - estimate(passingAnInteger, globals);
        var real = constantPoolSize(passingAFunction, globals) - constantPoolSize(passingAnInteger, globals);

        assertThat(estimated + ENTRIES_OF_A_LINKAGE_TYPE)
                .as("estimated %d, real %d", estimated, real)
                .isGreaterThanOrEqualTo(real);
    }

    /// `match` over calls that map exceptions to results (milestone 4 design 7.8): both outcomes bound, an unread
    /// error, a declared error, a method without a result, a constructor, and guards, one of which several leaves
    /// share. The estimate must still cover their real code.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "{ if let Ok(l) = new Lookup(1) { print(match l.parse(\"x\") { Ok(n) => n, Err(_) => 0 }); } }",
                "{ if let Ok(l) = new Lookup(1) { print(match l.parse(\"x\") { Ok(n) => n, Err(m) => m.length }); } }",
                "{ if let Ok(l) = new Lookup(1) { match l.find(1) { Ok(b) if b.size > 1 => print(1), Ok(_) => print(2),"
                        + " Err(e) => print(e.code()) } } }",
                "{ if let Ok(l) = new Lookup(1) { match l.find(1) { Ok(_) | Err(_) if l.pick(1) == \"1\" => print(1),"
                        + " _ => print(2) } } }",
                "{ if let Ok(l) = new Lookup(1) { match l.check(1) { Ok() => print(1), Err(e) => print(e.code()) } } }",
                "{ match new Lookup(2) { Ok(m) => print(m.pick(1)), Err(_) => print(0) } }",
                "{ let o: Option<i32> = Some(1); let c = o != None;"
                        + " print(match o { Some(1) | None if c => 1, _ => 2 }); }"
            })
    void theEstimateCoversTheRealCodeOfMatchOverResults(String text) {
        var globals = MemberFixtures.mappingScope();
        var statement = lower(text, globals).statements().getFirst();

        assertThat(ModuleSizeCheck.estimateBytes(statement))
                .isGreaterThanOrEqualTo(initializerCodeLength(text, globals));
    }

    /// Mapped calls whose `Result` is an ordinary value (milestone 4 design 3.3): stored and compared, discarded with
    /// `let _` (an unread error), passed to a script function, and the operand of an equality. The estimate must
    /// still cover their real code.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "{ if let Ok(l) = new Lookup(1) { let r = l.parse(\"x\"); print(r == Ok(1)); } }",
                "{ if let Ok(l) = new Lookup(1) { let _ = l.parse(\"x\"); let _ = l.check(1);"
                        + " let _ = new Lookup(2); } }",
                "fn orZero(r: Result<i32, string>) -> i32 { return 0; }\n"
                        + "{ if let Ok(l) = new Lookup(1) {"
                        + " print(orZero(l.parse(\"x\")) + orZero(l.parse(\"y\"))); } }",
                "{ if let Ok(l) = new Lookup(1) { print(1 + l.pick(1).length + if l.parse(\"x\") != Ok(1) { 1 }"
                        + " else { 2 }); } }"
            })
    void theEstimateCoversTheRealCodeOfMappedCallsAsValues(String text) {
        var globals = MemberFixtures.mappingScope();
        var statement = lower(text, globals).statements().getFirst();

        assertThat(ModuleSizeCheck.estimateBytes(statement))
                .isGreaterThanOrEqualTo(initializerCodeLength(text, globals));
    }

    /// A function that returns a mapped call's `Result` writes its scalars to the return registers after the call's
    /// materialisation (milestone 4 design 7.4, 7.8). The estimate of its body must still cover its real code.
    @Test
    void theEstimateCoversTheRealCodeOfAReturnedMappedCall() {
        var globals = MemberFixtures.mappingScope();
        var text = "fn parse(l: Lookup, s: string) -> Result<i32, string> { return l.parse(s); }";
        var function = lower(text, globals).functions().getFirst();
        var body = new BoundStatement.BlockStatement(function.body());

        assertThat(ModuleSizeCheck.estimateBytes(body))
                .isGreaterThanOrEqualTo(methodCodeLength(text, globals, "parse"));
    }

    /// Matches by type and by Java enum constant (milestone 4 design 7.7): `instanceof` tests, bindings cast to
    /// their class, the constants' static fields. The estimate must still cover their real code.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "{ let s: Shape = new Circle(); print(match s { Circle c => 1, Square q => 2, Triangle t => 3 }); }",
                "{ let c = Compass.NORTH; print(match c { Compass.NORTH => 1, Compass.SOUTH => 2 }); }",
                "{ let o: Option<Shape> = Some(new Square()); if let Some(Square q) = o { print(1); } }"
            })
    void theEstimateCoversTheRealCodeOfTypeAndEnumTests(String text) {
        var globals = javaPatternScope();
        var statement = lower(text, globals).statements().getFirst();

        assertThat(ModuleSizeCheck.estimateBytes(statement))
                .isGreaterThanOrEqualTo(initializerCodeLength(text, globals));
    }

    /// The classes type tests name and the enum constants enum tests read are entries of the constant pool.
    @Test
    void theEstimateCoversTheConstantPoolOfTypeAndEnumTests() {
        var globals = javaPatternScope();
        var text = """
                fn sides(shape: Shape) -> i32 {
                    return match shape { Circle c => 1, Square q => 2, Triangle t => 3 };
                }
                fn turn(compass: Compass) -> i32 {
                    return match compass { Compass.NORTH => 1, Compass.SOUTH => 2 };
                }
                print(sides(new Triangle()) + turn(Compass.SOUTH));
                """;

        var result = Compiler.compile(Source.of("test.script", text), "test", globals);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var model = ClassFile.of().parse(result.classes().getFirst().classBytes());

        assertThat(estimate(text, globals))
                .isGreaterThanOrEqualTo(model.constantPool().size());
    }

    /// Matches on `f32` and `string` values (milestone 4 design 7.7): comparisons, calls of `Floats.identical`,
    /// chains of `equals` tests, switches on hash codes and `compareTo` at range bounds. The estimate must still
    /// cover their real code.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "{ let x = 1.5; print(match x { 0.0 => 1, -0.0 => 2, f32.nan => 3, 2.0..3.0 => 4, _ => 0 }); }",
                "{ let x = 1.5; print(match x { 1.5 => 1, 2.5 => 2, 3.0..=4.0 => 3, _ => 0 }); }",
                "{ let s = \"a\"; print(match s { \"a\" => 1, \"b\" => 2, _ => 0 }); }",
                "{ let s = \"a\"; print(match s { \"Aa\" => 1, \"BB\" => 2, \"c\" => 3, \"d\" => 4, _ => 0 }); }",
                "{ let s = \"a\"; print(match s { \"a\"..\"n\" => 1, \"n\"..=\"z\" => 2, _ => 0 }); }",
                "{ let s: string? = \"a\"; print(match s { null => 0, \"a\" => 1, \"b\" => 2, \"c\" => 3, _ => 4 }); }"
            })
    void theEstimateCoversTheRealCodeOfFloatAndStringTests(String text) {
        var statement = lower(text).statements().getFirst();

        assertThat(ModuleSizeCheck.estimateBytes(statement)).isGreaterThanOrEqualTo(initializerCodeLength(text));
    }

    /// The literals and bounds of `f32` and `string` patterns are constants of the pool, which no other code of
    /// the module loads.
    @Test
    void theEstimateCoversTheConstantPoolOfFloatAndStringPatterns() {
        var text = new StringBuilder("fn word(s: string) -> i32 {\n    return match s {\n");
        for (var index = 0; index < 50; index++) {
            text.append("        \"w")
                    .append(index)
                    .append("\" => ")
                    .append(index)
                    .append(",\n");
            text.append("        \"r")
                    .append(index)
                    .append("a\"..\"r")
                    .append(index)
                    .append("b\" => 0,\n");
        }
        text.append("        _ => -1,\n    };\n}\nfn ratio(x: f32) -> i32 {\n    return match x {\n");
        for (var index = 0; index < 300; index++) {
            text.append("        ")
                    .append(index)
                    .append(".25 => ")
                    .append(index)
                    .append(",\n");
        }
        text.append("        _ => -1,\n    };\n}\nprint(word(\"w1\") + ratio(1.25));\n");

        var result = Compiler.compile(Source.of("test.script", text.toString()), "test", GlobalScope.EMPTY);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var model = ClassFile.of().parse(result.classes().getFirst().classBytes());

        assertThat(estimate(text.toString(), GlobalScope.EMPTY))
                .isGreaterThanOrEqualTo(model.constantPool().size());
    }

    /// Records read from Java (milestone 4 design 8.2): results taken apart, a nested and a nullable component, a
    /// nullable result, field reads, and a mapped call whose `Ok` is a record. The estimate must still cover their
    /// real code: each accessor call weighs as a Java call.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "{ let s = new Survey(); let m = s.mark(); print(m.x + s.mark().y); }",
                "{ let s = new Survey(); let p = s.plot(); print(p.label); }",
                "{ let s = new Survey(); print(match s.maybeMark() { Some(m) => m.z, None => 0.0 }); }",
                "{ let s = new Survey(); if let Some(w) = s.waypoint { print(w.x + s.origin.y); } }",
                "{ let s = new Survey(); print(match s.locate(\"a\") { Ok(m) => m.x, Err(_) => 0.0 }); }"
            })
    void theEstimateCoversTheRealCodeOfRecordsFromJava(String text) {
        var globals = RecordFixtures.scope();
        var statement = lower(text, globals).statements().getFirst();

        assertThat(ModuleSizeCheck.estimateBytes(statement))
                .isGreaterThanOrEqualTo(initializerCodeLength(text, globals));
    }

    /// Each accessor a module calls is a member reference of the constant pool, and each record class a class.
    @Test
    void theEstimateCoversTheConstantPoolOfRecordAccessors() {
        var globals = RecordFixtures.scope();
        var text = """
                let survey = new Survey();
                let plot = survey.plot();
                let next = match plot.next { Some(m) => m.x, None => 0.0 };
                let found = match survey.locate("a") { Ok(m) => m.y, Err(_) => 0.0 };
                let maybe = match survey.maybeMark() { Some(m) => m.z, None => 0.0 };
                print("${plot.label} ${next} ${found} ${survey.origin} ${maybe}");
                """;

        var result = Compiler.compile(Source.of("test.script", text), "test", globals);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var model = ClassFile.of().parse(result.classes().getFirst().classBytes());

        assertThat(estimate(text, globals))
                .isGreaterThanOrEqualTo(model.constantPool().size());
    }

    /// Records built for Java (milestone 4 design 8.2): arguments of a method, a constructor and a mapped call,
    /// nested and nullable records, a tag known or not, and field writes. The estimate must still cover their real
    /// code: each construction weighs as a Java call, its components as nodes.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "{ let s = new Survey(); s.moveTo(vec3(1.0, 2.0, 3.0)); }",
                "{ let a = vec3(1.0, 2.0, 3.0); let s = new Survey(a); "
                        + "s.survey(Plot { label: \"p\", at: a, next: Some(a) }); }",
                "{ let s = new Survey(); let o: Option<vec3> = None; s.aim(o); s.aim(None); s.aim(s.origin); }",
                "{ let s = Survey.at(vec3(1.0, 2.0, 3.0)); s.origin = s.mark(); "
                        + "s.waypoint = s.origin; s.origin += s.mark(); }",
                "{ let s = new Survey(); print(match s.settle(s.origin) { Ok(x) => x, Err(_) => 0.0 }); }"
            })
    void theEstimateCoversTheRealCodeOfRecordsToJava(String text) {
        var globals = RecordFixtures.scope();
        var statement = lower(text, globals).statements().getFirst();

        assertThat(ModuleSizeCheck.estimateBytes(statement))
                .isGreaterThanOrEqualTo(initializerCodeLength(text, globals));
    }

    /// Each record constructor a module calls is a member reference of the constant pool, and each record class a
    /// class.
    @Test
    void theEstimateCoversTheConstantPoolOfRecordConstructors() {
        var globals = RecordFixtures.scope();
        var text = """
                let at = vec3(1.0, 2.0, 3.0);
                let survey = new Survey(at);
                survey.survey(Plot { label: "p", at: at, next: Some(at) });
                survey.aim(at);
                survey.waypoint = None;
                """;

        var result = Compiler.compile(Source.of("test.script", text), "test", globals);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var model = ClassFile.of().parse(result.classes().getFirst().classBytes());

        assertThat(estimate(text, globals))
                .isGreaterThanOrEqualTo(model.constantPool().size());
    }

    /// Struct and sum type code (milestone 4 design 7.11): copies and comparisons weighed by their scalars, calls
    /// whose results are read from the return registers, constructions, matches on tags (a `tableswitch`) and on
    /// sparse `i32` literals and ranges (a `lookupswitch` and comparisons), an `if let` on an `Option` of a struct,
    /// and vector operations expanded inline. The estimate must still cover their real code.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "{ var w = Wide { a: 1, b: 1.5, c: \"c\", d: true }; let v = w; w.a += 1; print(w == v || w != v); }",
                "{ let w = made(1); let v = made(w.a); print(\"${w.c}${v.b}\"); }",
                "{ let e = Event.Hit { at: 1.5, by: \"b\" }; print(match e { Event.Miss(n) => n,"
                        + " Event.Hit { at, .. } => i32(at), Event.Idle => 0 }); }",
                "{ let e = Event.Miss(2); let f = if e == Event.Idle { e } else { Event.Hit { at: 0.5, by: \"x\" } };"
                        + " print(f != e); }",
                "{ let n = 7; print(match n { 0 | 1000 | 100000 => 0, 2..=9 | 20..=99 if n > 3 => 1,"
                        + " i32.min..=-1 => 2, _ => 3 }); }",
                "{ let o: Option<Wide> = Some(made(2)); if let Some(Wide { a, c, .. }) = o { print(\"${a}${c}\"); } }",
                "{ let v = vec3(1.0, 2.0, 3.0); let q = quat(0.0, 0.0, 0.0, 1.0);"
                        + " print(q.rotate(v).normalized() + v.cross(v) * v.dot(v) - -v / 2.0); }"
            })
    void theEstimateCoversTheRealCodeOfStructsAndSumTypes(String text) {
        var module = STRUCT_DECLARATIONS + text;
        var statement = lower(module).statements().getFirst();

        assertThat(ModuleSizeCheck.estimateBytes(statement)).isGreaterThanOrEqualTo(initializerCodeLength(module));
    }

    /// A function returning a struct writes each of its scalars to the return registers (milestone 4 design 7.4):
    /// the estimate of its body must still cover its real code.
    @Test
    void theEstimateCoversTheRealCodeOfAStructReturn() {
        var function = lower(STRUCT_DECLARATIONS).functions().getFirst();
        var body = new BoundStatement.BlockStatement(function.body());

        assertThat(function.symbol().name()).isEqualTo("made");
        assertThat(ModuleSizeCheck.estimateBytes(body))
                .isGreaterThanOrEqualTo(methodCodeLength(STRUCT_DECLARATIONS, GlobalScope.EMPTY, "made"));
    }

    /// Each scalar of a struct module variable has a cell, a linkage constant of the class (milestone 4 design
    /// 7.6): the estimate must still cover the real constant pool of many of them.
    @Test
    void theEstimateCoversTheConstantPoolOfStructModuleVariables() {
        var text = new StringBuilder(STRUCT_DECLARATIONS);
        for (var index = 0; index < 50; index++) {
            text.append("var w").append(index).append(" = made(").append(index).append(");\n");
            text.append("var e")
                    .append(index)
                    .append(" = Event.Miss(")
                    .append(index)
                    .append(");\n");
        }
        text.append("print(w49.c + \"${e49 == Event.Idle}\");\n");

        var result = Compiler.compile(Source.of("test.script", text.toString()), "test", GlobalScope.EMPTY);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var model = ClassFile.of().parse(result.classes().getFirst().classBytes());

        assertThat(estimate(text.toString(), GlobalScope.EMPTY))
                .isGreaterThanOrEqualTo(model.constantPool().size());
    }

    /// The host bridge `f$host` of an exported function taking or returning structs (milestone 4 design 8.3, 7.11)
    /// is weighed as a function: each accessor call and record construction as a Java call, each register read as
    /// a transfer. The estimate must still cover its real code, and the constant-pool entries of a module of
    /// bridged functions: nested and nullable records, scalars beside records, a record result and a scalar one.
    @Test
    void theEstimateCoversTheRealCodeAndConstantPoolOfBridges() {
        var globals = RecordFixtures.scope();
        var text = """
                export fn moved(plot: Plot, by: vec3, steps: i32) -> Plot {
                    return Plot { label: plot.label, at: plot.at + by * f32(steps), next: plot.next };
                }
                export fn sum(at: vec3) -> f32 { return at.x + at.y + at.z; }
                export fn origin() -> vec3 { return vec3(0.0, 0.0, 0.0); }
                """;

        var result = Compiler.compile(Source.of("test.script", text), "test", globals);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var model = ClassFile.of().parse(result.classes().getFirst().classBytes());
        var bridges = new ArrayList<String>();
        for (var function : lower(text, globals).functions()) {
            var name = function.symbol().name();
            if (name.endsWith(ScriptStacks.HOST_BRIDGE_SUFFIX)) {
                bridges.add(name);
                assertThat(ModuleSizeCheck.estimateOf(function).shortJumpBytes())
                        .as(name)
                        .isGreaterThanOrEqualTo(codeLength(model, name));
            }
        }

        assertThat(bridges).containsExactly("moved$host", "sum$host", "origin$host");
        assertThat(estimate(text, globals))
                .isGreaterThanOrEqualTo(model.constantPool().size());
    }

    /// The code that scalar expansion multiplies, which `CodeSizeEstimate` weighs exactly (milestone 4 design 7.11):
    /// local declarations, assignments and whole-value assignments; literals, local, cell and register reads,
    /// arithmetic, comparisons, the equality of structs, conversions, calls and block values as their operands;
    /// cell writes, of a scalar of a struct or of a whole module or global variable; and the switches, range
    /// tests, leaves and trivial arms of decision trees. Each statement is repeated after 300 constants and 300
    /// locals, so that its constants need an `ldc_w` and its local accesses a `wide`: the estimate of the
    /// repetitions must cover their real code.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "let r# = x;",
                "x = x + 7#0007 * x - x / (x | 1) % 7#0001 ^ ~x << 2 >>> 1;",
                "y = -y * f32(x) + #.25 / y;",
                "flag = !flag;",
                "flag = (x < #) == (y >= #.5);",
                "flag = (t == \"#\") != (t < \"#\");",
                "flag = (ncell == t) == (ncell != null);",
                "flag = w == made(#);",
                "flag = q != vec3(y, y, #.5);",
                "t = t + \"#\" + string(x) + string(y) + string(flag);",
                "x = i32(y) + cell + wcell.a + g.count + i32(g.pos.x);",
                "w = made(x + #);",
                "wcell = w;",
                "cell = x + #;",
                "ncell = t;",
                "g.count = x;",
                "q = q + q * y;",
                "x = { let b# = x + 1; b# * 2 };",
                "let r# = ncell;",
                "x = host.twice(x);",
                "x = twice(x);",
                "x = match x { 0 => 1, 1 => 2, 2 => 3, 3 => 4, 4 => 5, 5 => 6, 6 => 7, 7 => 8, 8 => 9, _ => # };",
                "x = match x { 1 => 1, 1000 => 2, 1000000 => 3, 2000000 => 4, 3000000 => 5, _ => # };",
                "x = match x { 100000..=199999 => 1, 200000..=299999 => 2, 300000..=399999 => 3, _ => # };",
                "x = match e { Event.Miss(m) if m > x => m, Event.Hit { at, by } => i32(at) + by.length, _ => # };",
                // Arms of nearly no code, so that the weights of the trees' bindings, switches, range tests and
                // guards are measured nearly alone.
                "match bg { Big { g0, g1, g2, g3, g4, g5, g6, g7, g8, g9, g10, g11, g12, g13, g14,"
                        + " g15, g16, g17, g18, g19, g20, g21, g22, g23, g24, g25, g26, g27, g28, g29 }"
                        + " => { t = g29; } }",
                "match m { Many.V0 => { x = 0; } Many.V1 => { x = 1; } Many.V2 => { x = 2; } Many.V3 => { x = 3; }"
                        + " Many.V4 => { x = 4; } Many.V5 => { x = 5; } Many.V6 => { x = 6; } Many.V7 => { x = 7; }"
                        + " Many.V8 => { x = 8; } Many.V9 => { x = 9; } Many.V10 => { x = 10; }"
                        + " Many.V11(k) => { x = k; } Many.V12(r) => { t = r; } }",
                "match x { 1 | 2 | 3 | 100000 | 200000 | 300000 | 400000 | 500000 => { x = 0; } _ => {} }",
                "match x { -2147483648..=-1000000 | 1000000..=2000000 | 3000000..=4000000 => { x = 0; } _ => {} }",
                "match m { Many.V11(_) | Many.V12(_) if x > 1 => { x = 1; } _ => {} }"
            })
    void theEstimateCoversTheRealCodeOfExactlyWeighedNodes(String statement) {
        var globals = exactlyWeighedScope();
        var none = exactlyWeighedModule(statement, 0);
        var many = exactlyWeighedModule(statement, 50);

        var estimated = functionEstimate(many, globals, "many") - functionEstimate(none, globals, "many");
        var real = methodCodeLength(many, globals, "many") - methodCodeLength(none, globals, "many");

        assertThat(estimated).as("estimated %d, real %d", estimated, real).isGreaterThanOrEqualTo(real);
    }

    /// The register writes of a struct return, each of a local read with a `wide`, after 300 constants so that the
    /// registers' constant needs an `ldc_w`, are weighed exactly: the estimate must still cover their real code.
    @Test
    void theEstimateCoversTheRealCodeOfRegisterWrites() {
        var text = new StringBuilder("struct Big { f0: f32");
        var fields = new StringBuilder("f0: v");
        for (var field = 1; field < 100; field++) {
            text.append(", f").append(field).append(": f32");
            fields.append(", f").append(field).append(": v");
        }
        text.append(" }\nfn constants() {\n");
        for (var index = 0; index < 300; index++) {
            text.append("    print(").append(index).append(".5);\n");
        }
        text.append("}\nfn big(f: f32) -> Big {\n");
        for (var index = 0; index < 300; index++) {
            text.append("    let filler").append(index).append(" = f;\n");
        }
        text.append("    let v = f;\n    return Big { ").append(fields).append(" };\n}\n");

        assertThat(functionEstimate(text.toString(), GlobalScope.EMPTY, "big"))
                .isGreaterThanOrEqualTo(methodCodeLength(text.toString(), GlobalScope.EMPTY, "big"));
    }

    /// The counted locals of a function, after 300 others so that each access is `wide`, take pool slots whose
    /// prologue, cleanup handler and the releases of each `return` and `break` the estimate must still cover.
    @Test
    void theEstimateCoversTheRealCodeOfThePoolAndItsReleases() {
        var text = new StringBuilder("fn pooled(n: i32) -> i32 {\n");
        for (var index = 0; index < 300; index++) {
            text.append("    let filler").append(index).append(" = n;\n");
        }
        for (var index = 0; index < 10; index++) {
            text.append("    var list").append(index).append(" = [n];\n");
        }
        text.append("    var i = 0;\n    while i < n {\n");
        for (var index = 0; index < 5; index++) {
            text.append("        if i == ").append(index).append(" { break; }\n");
            text.append("        if n == ")
                    .append(index)
                    .append(" { return list")
                    .append(index);
            text.append(".length; }\n");
        }
        text.append("        i += 1;\n    }\n    return list9.length + list0.length;\n}\n");

        var estimated = functionEstimate(text.toString(), GlobalScope.EMPTY, "pooled");
        var real = methodCodeLength(text.toString(), GlobalScope.EMPTY, "pooled");

        assertThat(estimated).as("estimated %d, real %d", estimated, real).isGreaterThanOrEqualTo(real);
        assertThat(estimated).as("estimated %d, real %d", estimated, real).isLessThan(real * 4);
    }

    /// A function beyond 32767 bytes, which the Class-File API builds with long jumps (a `goto_w`, or an inverted
    /// jump over one), passes the size check, verifies, and its estimate with long jumps covers its real code. Its
    /// 300 first locals make every later local access `wide`, as the estimate assumes.
    @Test
    void theLongJumpEstimateCoversTheRealCodeOfALargeFunction() {
        var text = new StringBuilder("fn large(dt: f32, n: i32) -> vec3 {\n");
        for (var index = 0; index < 300; index++) {
            text.append("    let filler").append(index).append(" = n;\n");
        }
        text.append("    var p = vec3(0.0, 0.0, 0.0);\n    let vel = vec3(1.0, 2.0, 3.0);\n    var i = 0;\n");
        text.append("    while i < n {\n        if dt > 0.0 {\n");
        for (var index = 0; index < 400; index++) {
            text.append("            p = p + vel * dt;\n");
        }
        text.append("        } else {\n            p = match n { 0 => p, _ => -p };\n        }\n");
        text.append("        i += 1;\n    }\n    return p;\n}\n");

        var result = Compiler.compile(Source.of("test.script", text.toString()), "test", GlobalScope.EMPTY);
        assertThat(result.diagnostics()).isEmpty();
        var bytes = result.classes().getFirst().classBytes();
        var real = codeLength(ClassFile.of().parse(bytes), "large");
        var function = lower(text.toString()).functions().getFirst();
        var estimate = CodeSizeEstimate.of(new BoundStatement.BlockStatement(function.body()));

        assertThat(real).isGreaterThan(CodeSizeEstimate.SHORT_JUMP_CODE_LIMIT);
        assertThat(estimate.longJumpBytes()).isGreaterThanOrEqualTo(real);
        assertThat(ModuleClassEmitter.classFileApi(JavaClasses.EMPTY).verify(bytes))
                .isEmpty();
    }

    @Test
    void tooManyModuleVariablesForOneClassGetADiagnostic() {
        var text = new StringBuilder();
        for (var index = 0; index < 10_000; index++) {
            text.append("var v").append(index).append(" = 0;\n");
        }

        var result = Compiler.compile(Source.of("test.script", text.toString()), "test", GlobalScope.EMPTY);

        assertThat(result.diagnostics())
                .extracting(Diagnostic::message)
                .containsExactly("module is too large to compile: it has too many distinct constants");
    }

    /// Returns a scope declaring a sealed interface whose permitted classes are all declared, and a Java enum.
    private static GlobalScope javaPatternScope() {
        return TypeFixtures.scopeDeclaring(
                CellFixtures.SHAPE,
                CellFixtures.CIRCLE,
                CellFixtures.SQUARE,
                CellFixtures.TRIANGLE,
                TypeFixtures.COMPASS);
    }

    /// Returns the definitions of a VM in which the module `name` of source `text` is installed.
    private static GlobalScope scopeWithModule(String name, String text) {
        var vm = Engine.create().newVm(_ -> {});
        vm.load(Source.of(name + ".script", text));
        return ApiAccess.factory().runtimeOf(vm).globals().scope();
    }

    /// Returns a scope with a host function `host.twice`, an `i32` global `g.count` and a `vec3` global `g.pos`.
    private static GlobalScope exactlyWeighedScope() {
        var engine = Engine.builder()
                .mapRecord(RecordFixtures.Mark.class, "vec3")
                .defineFunction("host.twice", MethodHandles.identity(int.class))
                .build();
        var vm = engine.newVm(_ -> {});
        vm.defineVariable("g.count", ScriptType.I32, 0);
        vm.defineVariable("g.pos", ScriptType.of(RecordFixtures.Mark.class), new RecordFixtures.Mark(1, 2, 3));
        return ApiAccess.factory().runtimeOf(vm).globals().scope();
    }

    /// Returns a module whose function `many` repeats `statement`, its `#` replaced by the index of the repetition,
    /// `repetitions` times after 300 locals, and whose function `constants` first uses 300 constants.
    private static String exactlyWeighedModule(String statement, int repetitions) {
        var text = new StringBuilder(STRUCT_DECLARATIONS);
        text.append("enum Many { V0, V1, V2, V3, V4, V5, V6, V7, V8, V9, V10, V11(i32), V12(string) }\n");
        text.append("struct Big { g0: string");
        for (var field = 1; field < 30; field++) {
            text.append(", g").append(field).append(": string");
        }
        text.append(" }\nfn big(s: string) -> Big { return Big { g0: s");
        for (var field = 1; field < 30; field++) {
            text.append(", g").append(field).append(": s");
        }
        text.append(" }; }\n");
        text.append("var cell = 0;\nvar ncell: string? = \"s\";\nvar wcell = made(0);\n");
        text.append("fn twice(n: i32) -> i32 { return n * 2; }\n");
        text.append("fn constants() {\n");
        for (var index = 0; index < 300; index++) {
            text.append("    print(").append(index).append(".5);\n");
        }
        text.append("}\nfn many(n: i32, f: f32, s: string) -> i32 {\n");
        for (var index = 0; index < 300; index++) {
            text.append("    let filler").append(index).append(" = n;\n");
        }
        text.append("    var x = n;\n    var y = f;\n    var flag = n > 0;\n    var t = s;\n    var w = made(n);\n");
        text.append("    var e = Event.Miss(n);\n    var q = vec3(f, f, f);\n    let bg = big(s);\n");
        text.append("    let m = Many.V12(s);\n");
        for (var index = 0; index < repetitions; index++) {
            text.append("    ")
                    .append(statement.replace("#", Integer.toString(index)))
                    .append('\n');
        }
        return text.append("    return x + w.a + i32(q.x) + t.length + i32(y);\n}\n")
                .toString();
    }

    /// Returns the estimate of the body of the function `name` of the module `text`.
    private static int functionEstimate(String text, GlobalScope globals, String name) {
        for (var function : lower(text, globals).functions()) {
            if (function.symbol().name().equals(name)) {
                return ModuleSizeCheck.estimateOf(function).shortJumpBytes();
            }
        }
        throw new AssertionError("no function " + name);
    }

    /// Returns the definitions of an engine that declares [Hooks] and the JDK interfaces its methods take.
    private static GlobalScope conversionScope() {
        return TypeFixtures.scopeDeclaring(
                new DeclaredClass(IntUnaryOperator.class, "IntUnaryOperator"),
                new DeclaredClass(Runnable.class, "Runnable"),
                new DeclaredClass(IntPredicate.class, "IntPredicate"),
                new DeclaredClass(IntSupplier.class, "IntSupplier"),
                new DeclaredClass(IntBinaryOperator.class, "IntBinaryOperator"),
                new DeclaredClass(Hooks.class, "Hooks"));
    }

    /// Returns the size of the constant pool of the class of the module `text` compiles to.
    private static int constantPoolSize(String text, GlobalScope globals) {
        var result = Compiler.compile(Source.of("test.script", text), "test", globals);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        return ClassFile.of()
                .parse(result.classes().getFirst().classBytes())
                .constantPool()
                .size();
    }

    private static int estimate(String text, GlobalScope globals) {
        return ModuleSizeCheck.estimateConstantPoolEntries(lower(text, globals), globals.javaClasses());
    }

    private static BoundModule lower(String text) {
        return lower(text, GlobalScope.EMPTY);
    }

    private static BoundModule lower(String text, GlobalScope globals) {
        var source = new SourceText("test.script", text);
        var bag = new DiagnosticBag(source);
        var module = Checker.check(Parser.parse(source, Lexer.tokenize(source, bag), bag), "test", globals, bag);
        assertThat(bag.hasErrors()).isFalse();
        return Lowerer.lower(module, globals.javaClasses().structRecords(), CompilerSettings.PRODUCTION);
    }

    private static String literalOf(Type type) {
        return switch ((BuiltinType) type) {
            case I32 -> "1";
            case F32 -> "1.5";
            case BOOL -> "true";
            default -> "\"s\"";
        };
    }

    private static int methodCodeLength(String text, GlobalScope globals, String methodName) {
        var result = Compiler.compile(Source.of("test.script", text), "test", globals);
        assertThat(result.hasErrors()).isFalse();
        var model = ClassFile.of().parse(result.classes().getFirst().classBytes());
        var method = model.methods().stream()
                .filter(candidate -> candidate.methodName().stringValue().equals(methodName))
                .findFirst()
                .orElseThrow();
        return method.findAttribute(Attributes.code()).orElseThrow().codeLength();
    }

    private static int initializerCodeLength(String text) {
        return initializerCodeLength(text, GlobalScope.EMPTY);
    }

    private static int initializerCodeLength(String text, GlobalScope globals) {
        var result = Compiler.compile(Source.of("test.script", text), "test", globals);
        assertThat(result.hasErrors()).isFalse();
        var model = ClassFile.of().parse(result.classes().getFirst().classBytes());
        var length = 0;
        for (var method : model.methods()) {
            if (method.methodName().stringValue().startsWith(ScriptStacks.INITIALIZER_METHOD_NAME)) {
                length += method.findAttribute(Attributes.code()).orElseThrow().codeLength();
            }
        }
        return length;
    }

    /// Returns the length of the code of the method `methodName` of `model`.
    private static int codeLength(ClassModel model, String methodName) {
        for (var method : model.methods()) {
            if (method.methodName().equalsString(methodName)) {
                return method.findAttribute(Attributes.code()).orElseThrow().codeLength();
            }
        }
        throw new AssertionError("no method " + methodName);
    }

    /// The estimate of a function's code and its real size.
    private record Measure(int estimate, int real) {}

    /// A declared class whose static methods take host functional interfaces of the JDK, for conversions.
    public static final class Hooks {

        private Hooks() {}

        /// Returns 1 if `value`, else 0.
        public static int count(boolean value) {
            return value ? 1 : 0;
        }

        /// Returns what `operator` gives for 1.
        public static int apply(IntUnaryOperator operator) {
            return operator.applyAsInt(1);
        }

        /// Runs `runnable`.
        public static void run(Runnable runnable) {
            runnable.run();
        }

        /// Returns what `predicate` says of 1.
        public static boolean test(IntPredicate predicate) {
            return predicate.test(1);
        }

        /// Returns what `supplier` gives.
        public static int get(IntSupplier supplier) {
            return supplier.getAsInt();
        }

        /// Returns what `operator` gives for 1 and 2.
        public static int combine(IntBinaryOperator operator) {
            return operator.applyAsInt(1, 2);
        }
    }
}
