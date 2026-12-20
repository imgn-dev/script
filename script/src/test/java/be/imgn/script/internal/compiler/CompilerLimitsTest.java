package be.imgn.script.internal.compiler;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Diagnostic;
import be.imgn.script.Engine;
import be.imgn.script.RecordMappingTest.Sixteen;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.codegen.ModuleClassEmitter;
import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.semantics.ExpectedResult;
import be.imgn.script.internal.semantics.MemberFixtures;
import be.imgn.script.internal.vm.GlobalScope;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.invoke.MethodHandles;
import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/// Hostile or merely huge scripts must get diagnostics, never a JVM error (`docs/design/03-05-emitter.md` 3.5).
/// These sources are generated because as script files they would be megabytes; the smaller cases are also in the
/// script suite.
class CompilerLimitsTest {

    /// The largest code a JVM method may have, in bytes.
    private static final int MAX_CODE_LENGTH = 65_535;

    @Test
    void deeplyNestedParenthesesGetADiagnostic() {
        var source = "print(" + "(".repeat(5_000) + "1" + ")".repeat(5_000) + ");";

        assertThat(codesOf(source)).containsExactly("E0105");
    }

    @Test
    void aLongChainOfPrefixOperatorsGetsADiagnostic() {
        assertThat(codesOf("print(" + "!".repeat(100_000) + "true);")).containsExactly("E0105");
    }

    @Test
    void aLongChainOfBinaryOperatorsGetsADiagnostic() {
        assertThat(codesOf("print(1" + " + 1".repeat(100_000) + ");")).containsExactly("E0105");
    }

    @Test
    void deeplyNestedInterpolationsGetADiagnostic() {
        assertThat(codesOf("print(" + "\"${".repeat(100_000) + "1" + "}\"".repeat(100_000) + ");"))
                .containsExactly("E0105");
    }

    @Test
    void aLongChainOfMemberAccessesGetsADiagnostic() {
        assertThat(codesOf("print(x" + ".y".repeat(100_000) + ");")).containsExactly("E0105");
    }

    @Test
    void deeplyNestedBlocksGetOneDiagnostic() {
        assertThat(codesOf("{".repeat(10_000) + "print(1);" + "}".repeat(10_000)))
                .containsExactly("E0105");
    }

    /// Constructions nested almost as deeply as the parser allows, each read through a field, are lowered without
    /// exhausting the stack: every level adds only a few frames to the lowering's recursion. Each level is two: the
    /// field read is one around the construction, and so around its field's value.
    @Test
    void constructionsNestedUpToTheLimitCompile() {
        assertThat(codesOf(nestedConstructions(127))).isEmpty();
        assertThat(codesOf(nestedConstructions(128))).containsExactly("E0105");
    }

    private static String nestedConstructions(int levels) {
        var value = "Box { value: ".repeat(levels) + "1" + " }.value".repeat(levels);
        return "struct Box { value: i32 }\nfn f() -> i32 { return " + value + "; }\nprint(f());";
    }

    @Test
    void aLongElseIfChainIsLimitedOnlyByTheSizeOfTheCode() {
        assertThat(codesOf(elseIfChain(200))).isEmpty();
        assertThat(codesOf(elseIfChain(5_000))).containsExactly("E0209");
    }

    @Test
    void anOverlongStringLiteralGetsADiagnostic() {
        var source = "print(\"" + "x".repeat(70_000) + "\");";

        var result = Compiler.compile(Source.of("long.script", source), "long", GlobalScope.EMPTY);

        assertThat(result.diagnostics())
                .extracting(Diagnostic::message)
                .containsExactly("string is too long for a constant: 70000 bytes, the limit is 65535");
    }

    @Test
    void aStringLiteralCountsItsBytesInModifiedUtf8() {
        // The euro sign takes three bytes, so 22000 of them exceed the limit although the string has 22000 characters.
        assertThat(codesOf("print(\"" + "€".repeat(22_000) + "\");")).containsExactly("E0010");
        assertThat(codesOf("print(\"" + "x".repeat(65_535) + "\");")).isEmpty();
    }

    @Test
    void aStatementTooLargeForOneMethodGetsADiagnostic() {
        // A balanced tree stays within the depth limit while generating far more than 64 KiB of code.
        var term = "1";
        for (var level = 0; level < 15; level++) {
            term = "(" + term + " + " + term + ")";
        }

        var result = Compiler.compile(Source.of("huge.script", "print(" + term + ");"), "huge", GlobalScope.EMPTY);

        assertThat(result.diagnostics())
                .extracting(Diagnostic::message)
                .containsExactly("module is too large to compile: this statement generates too much code");
    }

    /// Each Java call has an allowance for its handler, cast and null check (milestone 3 design 7.7): a statement of
    /// thousands of them gets the diagnostic, and a function of hundreds compiles and verifies.
    @Test
    void javaCallsCountTheirHandlersInTheSizeOfTheCode() {
        var globals = MemberFixtures.scope();
        var term = "b.grow(1).area()";
        for (var level = 0; level < 12; level++) {
            term = "(" + term + " + " + term + ")";
        }
        var huge = Compiler.compile(
                Source.of("huge.script", "let b = new Box(1);\nprint(" + term + ");"), "huge", globals);
        var calls = new StringBuilder("fn many(b: Box) -> i32 {\n    var total = 0;\n");
        for (var index = 0; index < 100; index++) {
            calls.append("    total += b.grow(").append(index).append(").secret().area();\n");
        }
        var many = Compiler.compile(
                Source.of("many.script", calls.append("    return total;\n}").toString()), "many", globals);

        assertThat(huge.diagnostics())
                .extracting(Diagnostic::message)
                .containsExactly("module is too large to compile: this statement generates too much code");
        assertThat(many.hasErrors()).as("%s", many.diagnostics()).isFalse();
        var bytes = many.classes().getFirst().classBytes();
        assertThat(ModuleClassEmitter.classFileApi(globals.javaClasses()).verify(bytes))
                .isEmpty();
    }

    /// Each `if let` over a call that maps exceptions to results has an allowance for its mapped handler (plan
    /// amendment 9): a statement of thousands of them gets the diagnostic, and a function of a hundred compiles
    /// and verifies.
    @Test
    void mappedHandlersCountInTheSizeOfTheCode() {
        var globals = MemberFixtures.mappingScope();
        var huge = new StringBuilder("fn huge(lookup: Lookup) {\n");
        for (var index = 0; index < 2_000; index++) {
            huge.append("    if let Err(e) = lookup.find(").append(index).append(") { print(e.code()); }\n");
        }
        var hugeResult =
                Compiler.compile(Source.of("huge.script", huge.append("}").toString()), "huge", globals);
        var many = new StringBuilder("fn many(lookup: Lookup) -> i32 {\n    var total = 0;\n");
        for (var index = 0; index < 50; index++) {
            many.append("    if let Ok(box) = lookup.find(").append(index).append(") { total += box.size; }");
            many.append(" else if let Err(m) = lookup.parse(\"x\") { total += m.length; }\n");
        }
        var manyResult = Compiler.compile(
                Source.of("many.script", many.append("    return total;\n}").toString()), "many", globals);

        assertThat(hugeResult.diagnostics())
                .extracting(Diagnostic::message)
                .containsExactly("module is too large to compile: function 'huge' generates too much code");
        assertThat(manyResult.hasErrors()).as("%s", manyResult.diagnostics()).isFalse();
        var bytes = manyResult.classes().getFirst().classBytes();
        assertThat(ModuleClassEmitter.classFileApi(globals.javaClasses()).verify(bytes))
                .isEmpty();
    }

    @Test
    void aFunctionTooLargeForOneMethodGetsADiagnostic() {
        var term = "1";
        for (var level = 0; level < 15; level++) {
            term = "(" + term + " + " + term + ")";
        }

        var result = Compiler.compile(
                Source.of("huge.script", "fn huge() -> i32 { return " + term + "; }"), "huge", GlobalScope.EMPTY);

        assertThat(result.diagnostics())
                .extracting(Diagnostic::message)
                .containsExactly("module is too large to compile: function 'huge' generates too much code");
    }

    /// Scalar expansion multiplies the nodes of vector code, which the size check weighs by what each emits
    /// (milestone 4 design 7.11): a function of 500 `vec3` updates, about 23 KiB of real code since each update
    /// reuses the slots of the one before, passes the check, verifies and runs.
    @Test
    void aFunctionOfFiveHundredVectorUpdatesCompilesAndRuns() {
        var source = new StringBuilder("export fn moved(dt: f32) -> f32 {\n");
        source.append("    var p = vec3(0.0, 0.0, 0.0);\n    let vel = vec3(1.0, 2.0, 3.0);\n");
        source.append("    p = p + vel * dt;\n".repeat(500));
        source.append("    return p.x + p.y + p.z;\n}\n");

        var vm = Engine.create().newVm(_ -> {});

        assertThat(compileAndInstall(vm, "vectors", source.toString())).isEmpty();
        assertThat(vm.call("vectors", "moved", 1.0f)).isEqualTo(3000.0f);
    }

    /// The decision trees of large matches on `i32` (milestone 4 design 7.7, 7.11): 450 literal arms, one
    /// `tableswitch`, and 400 disjoint ranges, a binary search of range tests, pass the size check, verify and run.
    @Test
    void largeMatchesOnIntegersCompileAndRun() {
        var source = new StringBuilder("export fn literals(x: i32) -> i32 {\n    return match x {\n");
        for (var arm = 0; arm < 450; arm++) {
            source.append("        ").append(3 * arm).append(" => ").append(arm).append(",\n");
        }
        source.append("        _ => -1\n    };\n}\nexport fn ranges(x: i32) -> i32 {\n    return match x {\n");
        for (var arm = 0; arm < 400; arm++) {
            var low = 3 * arm;
            source.append("        ")
                    .append(low)
                    .append("..=")
                    .append(low + 1)
                    .append(" => ")
                    .append(arm)
                    .append(",\n");
        }
        source.append("        _ => -1\n    };\n}\n");

        var vm = Engine.create().newVm(_ -> {});

        assertThat(compileAndInstall(vm, "matches", source.toString())).isEmpty();
        assertThat(vm.call("matches", "literals", 3 * 449)).isEqualTo(449);
        assertThat(vm.call("matches", "literals", 1)).isEqualTo(-1);
        assertThat(vm.call("matches", "ranges", 3 * 399 + 1)).isEqualTo(399);
        assertThat(vm.call("matches", "ranges", 2)).isEqualTo(-1);
    }

    /// Each scalar of a struct local takes a slot of its own (milestone 4 design 7.2): 520 copies of a struct of 127
    /// values need more slots than a JVM method has, which is reported before the size of its code.
    @Test
    void aFunctionWhoseStructLocalsNeedTooManySlotsGetsADiagnostic() {
        var source = new StringBuilder("struct Wide { f0: i32");
        for (var field = 1; field < 127; field++) {
            source.append(", f").append(field).append(": i32");
        }
        source.append(" }\nfn copies(wide: Wide) {\n");
        for (var copy = 0; copy < 520; copy++) {
            source.append("    let copy").append(copy).append(" = wide;\n");
        }
        source.append("}\n");

        var result = Compiler.compile(Source.of("wide.script", source.toString()), "wide", GlobalScope.EMPTY);

        assertThat(result.diagnostics())
                .extracting(Diagnostic::message)
                .containsExactly("module is too large to compile: function 'copies' needs more than 65535 local slots");
    }

    @Test
    void aSnippetTooLargeForOneMethodGetsADiagnosticAtItsStart() {
        var term = "1";
        for (var level = 0; level < 15; level++) {
            term = "(" + term + " + " + term + ")";
        }

        var result = Compiler.compileSnippet(
                Source.of("<snippet>", "\n  let unused = 0;\n" + term), ExpectedResult.ANY, GlobalScope.EMPTY);

        assertThat(result.diagnostics()).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo("E0209");
            assertThat(diagnostic.message())
                    .isEqualTo("module is too large to compile: the snippet generates too much code");
            assertThat(requireNonNull(diagnostic.location()).line()).isEqualTo(2);
            assertThat(diagnostic.location().column()).isEqualTo(3);
        });
    }

    @Test
    void aFunctionWhoseBodyIsNestedTooDeeplyIsStillDeclared() {
        var source = "fn f() -> i32 { return " + "(".repeat(300) + "1" + ")".repeat(300) + "; }\nprint(f());";

        assertThat(codesOf(source)).containsExactly("E0105");
    }

    @Test
    void comparingLargeStringsInConstantsExhaustsTheFoldingBudget() {
        var source = new StringBuilder("const a0 = \"0123456789abcdef\";\n");
        for (var index = 1; index <= 11; index++) {
            source.append("const a")
                    .append(index)
                    .append(" = a")
                    .append(index - 1)
                    .append(" + a")
                    .append(index - 1)
                    .append(";\n");
        }
        // Each comparison is charged both 32 KiB operands, so the budget is exhausted after fifteen.
        for (var index = 0; index < 20; index++) {
            source.append("const same").append(index).append(" = a11 == a11;\n");
        }

        var result = Compiler.compile(Source.of("compare.script", source.toString()), "compare", GlobalScope.EMPTY);

        assertThat(result.diagnostics()).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.message())
                    .isEqualTo("constant expressions are too large in total; the limit is 1048576 bytes");
            assertThat(requireNonNull(diagnostic.location()).line()).isEqualTo(13 + 15);
        });
    }

    @Test
    void moreThanEightMebibytesOfStringConstantsGetADiagnostic() {
        var source = new StringBuilder();
        for (var index = 0; index < 130; index++) {
            source.append("print(\"").append(index).append("x".repeat(65_000)).append("\");\n");
        }

        var result = Compiler.compile(Source.of("strings.script", source.toString()), "strings", GlobalScope.EMPTY);

        assertThat(result.diagnostics())
                .extracting(Diagnostic::message)
                .containsExactly("module is too large to compile: its string constants exceed 8388608 bytes");
    }

    /// The literals of `string` patterns are string constants of the class too.
    @Test
    void moreThanEightMebibytesOfStringPatternsGetADiagnostic() {
        var source = new StringBuilder("fn f(s: string) -> i32 {\n    return match s {\n");
        for (var index = 0; index < 130; index++) {
            source.append("        \"").append(index).append("x".repeat(65_000)).append("\" => 0,\n");
        }
        source.append("        _ => 1,\n    };\n}\nprint(f(\"\"));\n");

        var result = Compiler.compile(Source.of("patterns.script", source.toString()), "patterns", GlobalScope.EMPTY);

        assertThat(result.diagnostics())
                .extracting(Diagnostic::message)
                .containsExactly("module is too large to compile: its string constants exceed 8388608 bytes");
    }

    @Test
    void tooManyFunctionsForOneClassGetADiagnostic() {
        var source = new StringBuilder();
        for (var index = 0; index < 20_000; index++) {
            source.append("fn g").append(index).append("() { }\n");
        }

        assertThat(codesOf(source.toString())).containsExactly("E0209");
    }

    @Test
    void thousandsOfErrorsAndWarningsAreCapped() {
        var source = new StringBuilder("{\n");
        for (var index = 0; index < 5_000; index++) {
            source.append("    print(missing").append(index).append(");\n");
        }
        for (var index = 0; index < 5_000; index++) {
            source.append("    if true { break; print(").append(index).append("); }\n");
        }
        source.append("}");

        var codes = codesOf("while true { " + source + " break; }");

        assertThat(codes).hasSize(202);
        assertThat(codes).filteredOn("E0201"::equals).hasSize(100);
        assertThat(codes).filteredOn("W0002"::equals).hasSize(100);
        assertThat(codes).contains("E0236", "W0003");
    }

    @Test
    void manyStatementsAreSplitAcrossInitializerMethodsAndRunInOrder() {
        var source = new StringBuilder();
        for (var index = 0; index < 20_000; index++) {
            source.append("print(").append(index).append(");\n");
        }
        var printed = new ArrayList<String>();

        var result = Compiler.compile(Source.of("many.script", source.toString()), "many", GlobalScope.EMPTY);
        assertThat(result.diagnostics()).isEmpty();
        var bytes = result.classes().getFirst().classBytes();
        assertThat(ModuleClassEmitter.classFileApi(JavaClasses.EMPTY).verify(bytes))
                .isEmpty();
        ApiAccess.factory().runtimeOf(Engine.create().newVm(printed::add)).install(result);

        assertThat(printed).hasSize(20_000);
        assertThat(printed.getFirst()).isEqualTo("0");
        assertThat(printed.getLast()).isEqualTo("19999");
    }

    /// A host bridge (milestone 4 design 8.3) is a method of the module class, weighed as a function (design 7.11):
    /// the bridge of an exported function with the most parameter slots, 251 (plan amendment 105): 15 records of
    /// 16 values and 11 `i32`s, reads 240 components, each through a Java call with its handler, then builds a
    /// record of 16 from the function's registers. It passes the size check, verifies and runs.
    @Test
    void theBridgeOfAFunctionWithTheMostParameterSlotsCompilesAndRuns() {
        var vm = Engine.builder().declareStruct(Sixteen.class).build().newVm(_ -> {});
        var runtime = ApiAccess.factory().runtimeOf(vm);
        var parameters = new StringJoiner(", ");
        var arguments = new ArrayList<Object>();
        for (var index = 0; index < 15; index++) {
            parameters.add("s" + index + ": Sixteen");
            arguments.add(sixteen(index));
        }
        for (var index = 0; index < 11; index++) {
            parameters.add("n" + index + ": i32");
            arguments.add(index);
        }
        var source = "export fn widest(" + parameters + ") -> Sixteen { return s14; }";

        var result = Compiler.compile(
                Source.of("wide.script", source), "wide", runtime.globals().scope());
        assertThat(result.diagnostics()).isEmpty();
        var bytes = result.classes().getFirst().classBytes();
        assertThat(ModuleClassEmitter.classFileApi(runtime.globals().scope().javaClasses())
                        .verify(bytes))
                .isEmpty();
        runtime.install(result);

        assertThat(vm.call("wide", "widest", arguments.toArray())).isEqualTo(sixteen(14));
    }

    /// The allowances of milestone 4 design 7.11 against real classes. For each kind of code they weigh, a function
    /// repeating it `count` times passes the check, verifies, and has more than a sixteenth of a method's code
    /// limit, so that the estimate is not so generous that real functions cannot be written; and a function
    /// repeating it enough times that its real code would be twice the limit gets the diagnostic, not a failure
    /// to build the class file.
    @ParameterizedTest
    @MethodSource("weighedCode")
    void theAllowancesOfStructsAndRecordsMatchTheRealSizeOfTheirCode(WeighedCode code) {
        var runtime = ApiAccess.factory()
                .runtimeOf(Engine.builder()
                        .declareStruct(Sixteen.class)
                        .defineFunction("host.same", MethodHandles.identity(Sixteen.class))
                        .build()
                        .newVm(_ -> {}));
        var globals = runtime.globals().scope();

        var fits = Compiler.compile(Source.of("fits.script", code.function(code.count())), "fits", globals);
        assertThat(fits.diagnostics()).isEmpty();
        var bytes = fits.classes().getFirst().classBytes();
        var length = codeLengthOf(bytes, "many");
        var tooMany = code.count() * (2 * MAX_CODE_LENGTH / length + 1);
        var tooLarge = Compiler.compile(Source.of("large.script", code.function(tooMany)), "large", globals);

        assertThat(ModuleClassEmitter.classFileApi(globals.javaClasses()).verify(bytes))
                .isEmpty();
        assertThat(length).isGreaterThan(MAX_CODE_LENGTH / 16);
        assertThat(tooLarge.diagnostics())
                .extracting(Diagnostic::message)
                .containsExactly("module is too large to compile: function 'many' generates too much code");
    }

    /// The kinds of code of milestone 4 design 7.11, each with nearly as many repetitions as a function can hold:
    /// copies of structs (weighed per scalar), calls returning a struct (their transfers through the return
    /// registers), records passed to and returned by a host function (their components and accessor calls), and
    /// matches on a sum type (their decision trees: a tag switch, sub-patterns, a guard and alternatives).
    static List<WeighedCode> weighedCode() {
        return List.of(
                new WeighedCode("struct copies", "copy = other; other.a += #;", 1400),
                new WeighedCode("struct returns", "copy = made(#);", 420),
                new WeighedCode("record crossings", "crossed = host.same(crossed);", 34),
                new WeighedCode(
                        "decision trees",
                        "total += match event { Event.Miss(# | 7) => 1, Event.Miss(2..=9) => 2, Event.Hit { at, .. }"
                                + " if at > 1.0 => 3, Event.Push(1, n) | Event.Push(n, 1) => n, _ => # };",
                        96));
    }

    /// The allowances of milestone 5 design 5.4 against real classes, as above: for each kind of collection code,
    /// a function repeating it `count` times passes the check, verifies, and has more than a sixteenth of a
    /// method's code limit, and one whose real code would be twice the limit gets the diagnostic. The engine
    /// declares the host array `speeds`.
    @ParameterizedTest
    @MethodSource("weighedCollectionCode")
    void theAllowancesOfCollectionCodeMatchTheRealSizeOfTheirCode(WeighedCollectionCode code) {
        var runtime = ApiAccess.factory()
                .runtimeOf(Engine.builder()
                        .declareHostArray("speeds", ScriptType.F32)
                        .build()
                        .newVm(_ -> {}));
        var globals = runtime.globals().scope();

        var fits = Compiler.compile(Source.of("fits.script", code.function(code.count())), "fits", globals);
        assertThat(fits.diagnostics()).isEmpty();
        var bytes = fits.classes().getFirst().classBytes();
        var length = codeLengthOf(bytes, "many");
        var tooMany = code.count() * (2 * MAX_CODE_LENGTH / length + 1);
        var tooLarge = Compiler.compile(Source.of("large.script", code.function(tooMany)), "large", globals);

        assertThat(ModuleClassEmitter.classFileApi(globals.javaClasses()).verify(bytes))
                .isEmpty();
        assertThat(length).isGreaterThan(MAX_CODE_LENGTH / 16);
        assertThat(tooLarge.diagnostics())
                .extracting(Diagnostic::message)
                .containsExactly("module is too large to compile: function 'many' generates too much code");
    }

    /// The kinds of collection code, each with nearly as many repetitions as a function can hold: element reads
    /// and writes through places (their index checks and column accesses), `for var` loops (pins, hoisted columns
    /// and unwinding), snapshot loops, assignments and changes of nested lists (ownership: retains, releases and
    /// the pool of counted locals), map insertions and lookups (the helpers' calls), loops over a host array, and
    /// `==` on nested lists.
    static List<WeighedCollectionCode> weighedCollectionCode() {
        return List.of(
                new WeighedCollectionCode(
                        "element places",
                        "units[# % 2].hp += cells[# % 3]; units[1].alive = units[0].speed > #.5;",
                        200),
                new WeighedCollectionCode("for var loops", "for var unit in units { unit.hp += #; }", 265),
                new WeighedCollectionCode("snapshot loops", "for i, row in rows { total += row.length + i + #; }", 600),
                new WeighedCollectionCode("ownership", "rows = [[#], rows[0]]; rows[1].add(#);", 105),
                new WeighedCollectionCode(
                        "map operations",
                        "scores[\"k#\"] = #; total += scores[\"a\"]"
                                + " + match scores.get(\"x\") { Some(v) => v, None => 0 };",
                        135),
                new WeighedCollectionCode("host array loops", "for var speed in speeds { speed += #.0; }", 340),
                new WeighedCollectionCode("equality", "if rows == [[#]] { total += 1; }", 310));
    }

    private static int codeLengthOf(byte[] bytes, String methodName) {
        for (var method : ClassFile.of().parse(bytes).methods()) {
            if (method.methodName().equalsString(methodName)) {
                return method.findAttribute(Attributes.code()).orElseThrow().codeLength();
            }
        }
        throw new AssertionError("no method " + methodName);
    }

    /// Returns a record of 16 values, `first` then the 15 next integers.
    private static Sixteen sixteen(int first) {
        var n = first;
        return new Sixteen(
                n, n + 1, n + 2, n + 3, n + 4, n + 5, n + 6, n + 7, n + 8, n + 9, n + 10, n + 11, n + 12, n + 13,
                n + 14, n + 15);
    }

    private static String elseIfChain(int arms) {
        return "{ let n = 1; if n == 0 { print(0); }" + " else if n == 1 { print(1); }".repeat(arms) + " }";
    }

    /// Compiles `source` as the module `moduleName` for `vm` and, if it has no diagnostic, checks that its class
    /// verifies and installs it; returns its diagnostics.
    private static List<Diagnostic> compileAndInstall(Vm vm, String moduleName, String source) {
        var runtime = ApiAccess.factory().runtimeOf(vm);
        var globals = runtime.globals().scope();
        var result = Compiler.compile(Source.of(moduleName + ".script", source), moduleName, globals);
        if (result.diagnostics().isEmpty()) {
            var bytes = result.classes().getFirst().classBytes();
            assertThat(ModuleClassEmitter.classFileApi(globals.javaClasses()).verify(bytes))
                    .isEmpty();
            runtime.install(result);
        }
        return result.diagnostics();
    }

    private static List<String> codesOf(String source) {
        return Compiler.compile(Source.of("limits.script", source), "limits", GlobalScope.EMPTY).diagnostics().stream()
                .map(Diagnostic::code)
                .toList();
    }

    /// A kind of code that `ModuleSizeCheck` weighs: a statement whose `#` is replaced by the index of its
    /// repetition, of which a function of `count` repetitions fits in a method.
    record WeighedCode(String name, String statement, int count) {

        /// The types the statements use: a struct of every register kind and a sum type, besides the engine's
        /// struct `Sixteen`.
        private static final String DECLARATIONS = """
                struct Wide { a: i32, b: f32, c: string, d: bool, e: i32, f: f32, g: string, h: bool }
                enum Event { Miss(i32), Hit { at: f32, by: string }, Push(i32, i32), Idle }
                fn made(n: i32) -> Wide {
                    return Wide { a: n, b: 1.5, c: "c", d: true, e: n, f: 2.5, g: "g", h: false };
                }
                """;

        /// Returns a module of the declarations and of the function `many`, which repeats the statement
        /// `repetitions` times.
        String function(int repetitions) {
            var text = new StringBuilder(DECLARATIONS);
            text.append("fn many(wide: Wide, sixteen: Sixteen, event: Event) -> i32 {\n");
            text.append("    var copy = wide;\n    var other = wide;\n    var crossed = sixteen;\n");
            text.append("    var total = 0;\n");
            for (var index = 0; index < repetitions; index++) {
                text.append("    ")
                        .append(statement.replace("#", Integer.toString(index)))
                        .append('\n');
            }
            return text.append("    return total + copy.a + crossed.a;\n}\n").toString();
        }

        @Override
        public String toString() {
            return name;
        }
    }

    /// A kind of collection code that `ModuleSizeCheck` weighs: a statement whose `#` is replaced by the index of
    /// its repetition, of which a function of `count` repetitions fits in a method.
    record WeighedCollectionCode(String name, String statement, int count) {

        /// The collections the statements use: a list of structs, a nested list and a map in module variables,
        /// besides the parameter `cells` and the engine's host array `speeds`.
        private static final String DECLARATIONS = """
                struct Unit { hp: i32, speed: f32, alive: bool }
                var units = [Unit { hp: 1, speed: 1.0, alive: true }, Unit { hp: 2, speed: 0.5, alive: false }];
                var rows = [[1], [2, 3]];
                var scores = ["a": 1];
                """;

        /// Returns a module of the declarations and of the function `many`, which repeats the statement
        /// `repetitions` times.
        String function(int repetitions) {
            var text = new StringBuilder(DECLARATIONS);
            text.append("fn many(cells: List<i32>) -> i32 {\n    var total = 0;\n");
            for (var index = 0; index < repetitions; index++) {
                text.append("    ")
                        .append(statement.replace("#", Integer.toString(index)))
                        .append('\n');
            }
            return text.append("    return total;\n}\n").toString();
        }

        @Override
        public String toString() {
            return name;
        }
    }
}
