package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.assertj.core.api.Assertions.tuple;

import be.imgn.script.ArenaFixtures.Gauge;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;

/// `Engine.analyze` (milestone 9 design 6): the tokens, the syntax tree and the diagnostics of a source, the symbol
/// at a position for every kind of name, and the completions at a position; on sources with errors too, on any
/// thread, without defining or running a class.
class SourceAnalysisTest {

    private static final String COMBAT = """
            export fn hit(power: i32) -> i32 { return power + 1; }

            export struct Damage { amount: i32 }

            export const MAX = 9;
            export var rounds = 0;
            export global fn answer() -> i32 { return 42; }
            """;

    private static final String GAME = """
            import combat;
            from combat import Damage, rounds;

            struct Point {
                x: i32,
                y: i32,
                fn sum(self) -> i32 { return self.x + self.y; }
                operator +(self, other: Point) -> Point { return Point { x: self.x + other.x, y: self.y + other.y }; }
            }

            enum Shape { Circle { radius: f32 }, Dot }

            const LIMIT = 3;
            var total = 0;

            fn grow(p: Point, by: i32) -> Point {
                let step = by * LIMIT;
                let moved = p + Point { x: step, y: 0 };
                return moved;
            }

            on tick(dt) {
                total = total + combat.hit(limit) + twice(answer()) + rounds + world.level;
                let gauge = new Gauge();
                let level = Gauge.CAPACITY + Gauge.full() + speeds.length + gauge.doubled();
                let damage = Damage { amount: combat.MAX };
                let shape = Shape.Circle { radius: dt };
                match shape {
                    Shape.Circle { radius } => print(radius + math.pi),
                    Shape.Dot => print(level + damage.amount),
                }
                print("${total}".length);
            }
            """;

    private final List<String> printed = new ArrayList<>();
    private final Engine engine = Engine.builder()
            .defineConstant("limit", ScriptType.I32, 5)
            .declareHostArray("speeds", ScriptType.F32)
            .declareEvent("tick", ScriptType.F32)
            .declareClass(Gauge.class)
            .build();
    private final Vm vm = newVm();

    @Test
    void tokensHaveTheirKindsWithCommentsAndInterpolationsAndOnlyWhitespaceBetweenThem() {
        var text = """
                // greeting
                let name = "Ada"; /* note */
                print("hi ${name}!" + 1.5 * 2);
                """;

        var tokens = analyze("tokens.script", text).tokens();

        assertThat(tokens)
                .extracting(token -> token.kind(), token -> textOf(text, token.location()))
                .containsExactly(
                        tuple(SourceToken.Kind.COMMENT, "// greeting"),
                        tuple(SourceToken.Kind.KEYWORD, "let"),
                        tuple(SourceToken.Kind.IDENTIFIER, "name"),
                        tuple(SourceToken.Kind.OPERATOR, "="),
                        tuple(SourceToken.Kind.STRING, "\"Ada\""),
                        tuple(SourceToken.Kind.PUNCTUATION, ";"),
                        tuple(SourceToken.Kind.COMMENT, "/* note */"),
                        tuple(SourceToken.Kind.IDENTIFIER, "print"),
                        tuple(SourceToken.Kind.PUNCTUATION, "("),
                        tuple(SourceToken.Kind.STRING, "\"hi ${"),
                        tuple(SourceToken.Kind.IDENTIFIER, "name"),
                        tuple(SourceToken.Kind.STRING, "}!\""),
                        tuple(SourceToken.Kind.OPERATOR, "+"),
                        tuple(SourceToken.Kind.NUMBER, "1.5"),
                        tuple(SourceToken.Kind.OPERATOR, "*"),
                        tuple(SourceToken.Kind.NUMBER, "2"),
                        tuple(SourceToken.Kind.PUNCTUATION, ")"),
                        tuple(SourceToken.Kind.PUNCTUATION, ";"));
        var end = 0;
        for (var token : tokens) {
            assertThat(text.substring(end, token.location().startOffset())).isBlank();
            end = token.location().endOffset();
        }
        assertThat(text.substring(end)).isBlank();
    }

    @Test
    void aBadCharacterAndAnUnterminatedCommentAreTokensToo() {
        var text = "let a = 1 # 2; /* open";

        var tokens = analyze("bad.script", text).tokens();

        assertThat(tokens)
                .extracting(token -> token.kind(), token -> textOf(text, token.location()))
                .contains(tuple(SourceToken.Kind.BAD, "#"), tuple(SourceToken.Kind.COMMENT, "/* open"));
    }

    @Test
    void theTreeHasEveryConstructWithItsSpanEachChildInsideItsParentInSourceOrder() {
        var analysis = analyze("game.script", GAME);
        var root = analysis.syntaxTree();

        assertThat(root.kind()).isEqualTo(SyntaxNode.Kind.MODULE);
        assertThat(root.location().startOffset()).isZero();
        assertThat(root.location().endOffset()).isEqualTo(GAME.length());
        assertThat(root.children())
                .extracting(SyntaxNode::kind)
                .containsExactly(
                        SyntaxNode.Kind.MODULE_IMPORT,
                        SyntaxNode.Kind.FROM_IMPORT,
                        SyntaxNode.Kind.STRUCT_DECLARATION,
                        SyntaxNode.Kind.ENUM_DECLARATION,
                        SyntaxNode.Kind.CONSTANT_DECLARATION,
                        SyntaxNode.Kind.VARIABLE_DECLARATION,
                        SyntaxNode.Kind.FUNCTION_DECLARATION,
                        SyntaxNode.Kind.EVENT_HANDLER);
        var point = root.children().get(2);
        assertThat(textOf(GAME, point.location())).startsWith("struct Point {").endsWith("}");
        assertThat(point.children())
                .extracting(SyntaxNode::kind)
                .containsExactly(
                        SyntaxNode.Kind.NAME,
                        SyntaxNode.Kind.FIELD_DECLARATION,
                        SyntaxNode.Kind.FIELD_DECLARATION,
                        SyntaxNode.Kind.FUNCTION_DECLARATION,
                        SyntaxNode.Kind.OPERATOR_DECLARATION);
        assertNested(root);
        assertThat(kindsIn(root))
                .contains(
                        SyntaxNode.Kind.MATCH_ARM,
                        SyntaxNode.Kind.FIELD_PATTERN,
                        SyntaxNode.Kind.CONSTRUCTION_EXPRESSION,
                        SyntaxNode.Kind.INTERPOLATED_STRING);
    }

    @Test
    void theDiagnosticsAreThoseOfCompilingAndASourceWithSeveralErrorsKeepsItsTokensTreeAndSymbols() {
        var text = """
                fn twiceOf(n: i32) -> i32 { return n * 2; }
                let a: i32 = "text";
                let b = missing + twiceOf(1);
                fn broken( {
                let c = twiceOf(a);
                """;

        var analysis = analyze("errors.script", text);

        var thrown = catchThrowableOfType(
                CompilationException.class, () -> engine.compile(Source.of("errors.script", text), vm.definitions()));
        assertThat(analysis.diagnostics()).hasSizeGreaterThan(2).isEqualTo(thrown.diagnostics());
        assertThat(analysis.tokens()).isNotEmpty();
        assertThat(analysis.syntaxTree().children()).isNotEmpty();
        assertNested(analysis.syntaxTree());
        var use = symbolAt(analysis, text, "twiceOf(a)", 0);
        assertThat(use.kind()).isEqualTo(SymbolInfo.Kind.FUNCTION);
        assertThat(use.definition().orElseThrow().line()).isEqualTo(1);
        assertThat(analysis.symbolAt(3, 9)).isEmpty();
    }

    @Test
    void localsParametersAndTheModulesOwnDeclarationsAreFoundAtTheirUsesAndDeclarations() {
        var analysis = analyze("game.script", GAME);

        assertThat(analysis.diagnostics()).isEmpty();
        assertSymbol(analysis, "step, y", SymbolInfo.Kind.LOCAL, "step", "i32", "step = ");
        assertSymbol(analysis, "step = ", SymbolInfo.Kind.LOCAL, "step", "i32", "step = ");
        assertSymbol(analysis, "by * LIMIT", SymbolInfo.Kind.PARAMETER, "by", "i32", "by: i32");
        assertSymbol(analysis, "LIMIT;", SymbolInfo.Kind.CONSTANT, "LIMIT", "i32", "LIMIT = 3");
        assertSymbol(analysis, "total + combat", SymbolInfo.Kind.MODULE_VARIABLE, "total", "i32", "total = 0");
        assertSymbol(analysis, "grow(", SymbolInfo.Kind.FUNCTION, "grow", "fn(Point, i32) -> Point", "grow(");
        assertSymbol(analysis, "Point {", SymbolInfo.Kind.STRUCT, "Point", "Point", "Point {");
        assertSymbol(analysis, "Point, by", SymbolInfo.Kind.STRUCT, "Point", "Point", "Point {");
        assertSymbol(analysis, "Shape.Circle {", SymbolInfo.Kind.ENUM, "Shape", "Shape", "Shape {");
        assertSymbol(analysis, "Circle { radius: dt", SymbolInfo.Kind.VARIANT, "Circle", "Shape", "Circle {");
        assertSymbol(analysis, "Dot =>", SymbolInfo.Kind.VARIANT, "Dot", "Shape", "Dot }");
        assertSymbol(analysis, "radius }", SymbolInfo.Kind.FIELD, "radius", "f32", "radius: f32");
        assertSymbol(analysis, "x + self.y", SymbolInfo.Kind.FIELD, "x", "i32", "x: i32");
        assertSymbol(analysis, "x: step", SymbolInfo.Kind.FIELD, "x", "i32", "x: i32");
        assertSymbol(analysis, "sum(self)", SymbolInfo.Kind.METHOD, "sum", "fn(Point) -> i32", "sum(self)");
        assertSymbol(
                analysis,
                "+ Point { x: step",
                SymbolInfo.Kind.METHOD,
                "operator +",
                "fn(Point, Point) -> Point",
                "operator +(self");
        assertSymbol(analysis, "dt }", SymbolInfo.Kind.PARAMETER, "dt", "f32", "dt)");
        assertThat(symbolAt(analysis, "step, y", 0).module()).isEmpty();
        assertThat(symbolAt(analysis, "LIMIT;", 0).module()).contains("game");
    }

    @Test
    void aLocalCapturedByALambdaABindingOfAPatternAndALoopVariableAreLocals() {
        var text = """
                fn scale(factor: i32, values: List<i32>) -> i32 {
                    let times = fn(x: i32) -> i32 => x * factor;
                    var total = 0;
                    for value in values { total += times(value); }
                    if let Some(first) = values.get(0) { total += first; }
                    return total;
                }
                """;
        var analysis = analyze("locals.script", text);

        var captured = symbolAt(analysis, text, "factor;", 0);
        assertThat(captured.kind()).isEqualTo(SymbolInfo.Kind.PARAMETER);
        assertThat(captured.definition().orElseThrow().startOffset()).isEqualTo(text.indexOf("factor"));
        assertThat(symbolAt(analysis, text, "x * factor", 0)
                        .definition()
                        .orElseThrow()
                        .startOffset())
                .isEqualTo(text.indexOf("x: i32"));
        assertThat(symbolAt(analysis, text, "value);", 0)
                        .definition()
                        .orElseThrow()
                        .startOffset())
                .isEqualTo(text.indexOf("value in"));
        var first = symbolAt(analysis, text, "first;", 0);
        assertThat(first).extracting(SymbolInfo::kind, SymbolInfo::type).containsExactly(SymbolInfo.Kind.LOCAL, "i32");
        assertThat(first.definition().orElseThrow().startOffset()).isEqualTo(text.indexOf("first)"));
        assertThat(symbolAt(analysis, text, "get(0)", 0))
                .extracting(SymbolInfo::kind, SymbolInfo::type)
                .containsExactly(SymbolInfo.Kind.BUILTIN, "fn(i32) -> Option<i32>");
    }

    @Test
    void importedNamesFindTheirDefinitionInTheExportingModule() {
        var analysis = analyze("game.script", GAME);

        var module = symbolAt(analysis, "combat.hit", 0);
        assertThat(module.kind()).isEqualTo(SymbolInfo.Kind.MODULE);
        assertThat(module.definition().orElseThrow()).isEqualTo(new SourceLocation("combat.script", 1, 1, 0, 0));
        assertForeign(symbolAt(analysis, "hit(limit)", 0), SymbolInfo.Kind.FUNCTION, "fn(i32) -> i32", "hit(");
        assertForeign(symbolAt(analysis, "MAX }", 0), SymbolInfo.Kind.CONSTANT, "i32", "MAX = ");
        assertForeign(symbolAt(analysis, "rounds + world", 0), SymbolInfo.Kind.MODULE_VARIABLE, "i32", "rounds = ");
        assertForeign(symbolAt(analysis, "Damage {", 0), SymbolInfo.Kind.STRUCT, "combat.Damage", "Damage {");
        assertForeign(symbolAt(analysis, "Damage, rounds", 0), SymbolInfo.Kind.STRUCT, "combat.Damage", "Damage {");
        assertForeign(symbolAt(analysis, "amount: combat", 0), SymbolInfo.Kind.FIELD, "i32", "amount: i32");
        assertForeign(symbolAt(analysis, "answer()", 0), SymbolInfo.Kind.FUNCTION, "fn() -> i32", "answer(");
        assertThat(symbolAt(analysis, "combat;", 0).kind()).isEqualTo(SymbolInfo.Kind.MODULE);
    }

    @Test
    void hostDefinitionsEventsAndJavaMembersHaveNoDefinitionInASource() {
        var analysis = analyze("game.script", GAME);

        assertHost(analysis, "limit)", SymbolInfo.Kind.CONSTANT, "limit", "i32");
        assertHost(analysis, "twice(", SymbolInfo.Kind.HOST_FUNCTION, "twice", "fn(i32) -> i32");
        assertHost(analysis, "level;", SymbolInfo.Kind.GLOBAL_VARIABLE, "world.level", "i32");
        assertHost(analysis, "world.", SymbolInfo.Kind.NAMESPACE, "world", "world");
        assertHost(analysis, "speeds.", SymbolInfo.Kind.HOST_ARRAY, "speeds", "Array<f32>");
        assertHost(analysis, "length +", SymbolInfo.Kind.BUILTIN, "length", "i32");
        assertHost(analysis, "tick(dt)", SymbolInfo.Kind.EVENT, "events.tick", "fn(f32)");
        assertHost(analysis, "Gauge()", SymbolInfo.Kind.JAVA_CLASS, "Gauge", "Gauge");
        assertHost(analysis, "Gauge.full", SymbolInfo.Kind.JAVA_CLASS, "Gauge", "Gauge");
        assertHost(analysis, "CAPACITY +", SymbolInfo.Kind.JAVA_MEMBER, "CAPACITY", "i32");
        assertHost(analysis, "full()", SymbolInfo.Kind.JAVA_MEMBER, "full", "fn() -> i32");
        assertHost(analysis, "doubled()", SymbolInfo.Kind.JAVA_MEMBER, "doubled", "fn() -> i32");
        assertHost(analysis, "math.pi", SymbolInfo.Kind.BUILTIN, "math", "math");
        assertHost(analysis, "pi)", SymbolInfo.Kind.BUILTIN, "math.pi", "f32");
        assertHost(analysis, "print(radius", SymbolInfo.Kind.BUILTIN, "print", "fn(T)");
        assertHost(analysis, "f32 }", SymbolInfo.Kind.BUILTIN, "f32", "f32");
    }

    /// The wrapping forms of `math` are completed and described as the other functions of `math` are.
    @Test
    void theWrappingFormsOfMathAreCompletedAndDescribed() {
        var text = """
                fn f() {
                    let h = math.wrappingAdd(1, 2);
                    print(math.zz);
                }
                """;
        var analysis = analyze("wrapping.script", text);

        assertThat(analysis.diagnostics()).extracting(Diagnostic::code).containsExactly("E0230");
        assertThat(membersAt(analysis, text, "math.zz"))
                .contains("math.wrappingAdd", "math.wrappingSub", "math.wrappingMul", "math.wrappingNeg");
        assertThat(symbolAt(analysis, text, "wrappingAdd(", 0))
                .extracting(SymbolInfo::kind, SymbolInfo::name)
                .containsExactly(SymbolInfo.Kind.BUILTIN, "math.wrappingAdd");
    }

    @Test
    void aPositionOnWhitespaceAPunctuationOrAnUnresolvedNameHasNoSymbol() {
        var text = "let a = missing + 1;\n";
        var analysis = analyze("unresolved.script", text);

        assertThat(analysis.symbolAt(1, 4)).isEmpty();
        assertThat(analysis.symbolAt(1, 9)).isEmpty();
        assertThat(analysis.symbolAt(1, 20)).isEmpty();
        assertThat(analysis.symbolAt(1, 5)).map(SymbolInfo::name).contains("a");
        assertThat(analysis.symbolAt(1, 6)).isEmpty();
        assertThat(analysis.symbolAt(9, 1)).isEmpty();
        assertThat(analysis.symbolAt(1, 99)).isEmpty();
        assertThatThrownBy(() -> analysis.symbolAt(0, 1))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("line must be at least 1: 0");
        assertThatThrownBy(() -> analysis.completionsAt(1, 0))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("column must be at least 1: 0");
    }

    @Test
    void completionsListTheVisibleNamesInnermostFirstWithTheNameBeingWrittenAsReference() {
        var text = """
                const LIMIT = 3;
                fn grow(by: i32) -> i32 {
                    let step = by * LIMIT;
                    return st;
                }
                fn other() -> i32 { let hidden = 1; return hidden; }
                """;
        var analysis = analyze("complete.script", text);

        var completions = analysis.completionsAt(4, 14);

        assertThat(completions)
                .extracting(SymbolInfo::name)
                .startsWith("step", "by")
                .contains("LIMIT", "grow", "other", "limit", "twice", "world", "print", "math", "i32", "i64")
                .doesNotContain("hidden");
        assertThat(completions.getFirst().reference())
                .isEqualTo(new SourceLocation("complete.script", 4, 12, text.indexOf("st;"), text.indexOf("st;") + 2));
        var fresh = analysis.completionsAt(3, 5);
        assertThat(fresh).extracting(SymbolInfo::name).contains("by", "LIMIT").doesNotContain("step");
        assertThat(fresh.getFirst().reference().startOffset())
                .isEqualTo(fresh.getFirst().reference().endOffset());
    }

    /// `i64` is a built-in type: its name, its literals, its constants and the values computed from them have it.
    @Test
    void i64IsABuiltInTypeOfItsLiteralsAndValues() {
        var text = """
                const BIG = 5000000000i64;
                fn twice(n: i64) -> i64 { return n * 2i64; }
                let doubled = twice(BIG);
                export let top = i64.max;
                print(doubled);
                """;
        var analysis = analyze("long.script", text);

        assertThat(analysis.diagnostics()).isEmpty();
        assertThat(symbolAt(analysis, text, "i64)", 0))
                .extracting(SymbolInfo::kind, SymbolInfo::name, SymbolInfo::type)
                .containsExactly(SymbolInfo.Kind.BUILTIN, "i64", "i64");
        assertThat(symbolAt(analysis, text, "BIG)", 0))
                .extracting(SymbolInfo::type)
                .isEqualTo("i64");
        assertThat(symbolAt(analysis, text, "doubled)", 0))
                .extracting(SymbolInfo::type)
                .isEqualTo("i64");
        assertThat(symbolAt(analysis, text, "max;", 0))
                .extracting(SymbolInfo::name, SymbolInfo::type)
                .containsExactly("i64.max", "i64");
    }

    /// Coroutines (milestone 10 design 8): `coroutine`, `start` and `wait` are keywords, `next` and `until`
    /// identifiers; the tree has the start and wait nodes; a coroutine function is found at its declaration, at a
    /// `start` and at a `wait f(args)`, with its `coroutine fn` type, a handle's members after a dot, and the
    /// coroutine functions among the completions.
    @Test
    void coroutineFunctionsAreFoundAtTheirDeclarationStartsAndWaits() {
        var text = """
                coroutine fn ask(n: i32) -> i32 {
                    wait next;
                    return n;
                }
                coroutine fn talk(ready: bool) {
                    wait until ready;
                    let answer = wait ask(2);
                    wait 0.5;
                }
                fn begin() {
                    let talking = start talk(true);
                    talking.done;
                    as
                }
                """;
        var analysis = analyze("talk.script", text);

        assertThat(analysis.tokens())
                .extracting(token -> token.kind(), token -> textOf(text, token.location()))
                .contains(
                        tuple(SourceToken.Kind.KEYWORD, "coroutine"),
                        tuple(SourceToken.Kind.KEYWORD, "wait"),
                        tuple(SourceToken.Kind.KEYWORD, "start"),
                        tuple(SourceToken.Kind.IDENTIFIER, "next"),
                        tuple(SourceToken.Kind.IDENTIFIER, "until"));
        assertThat(kindsIn(analysis.syntaxTree()))
                .contains(
                        SyntaxNode.Kind.START_EXPRESSION,
                        SyntaxNode.Kind.WAIT_STATEMENT,
                        SyntaxNode.Kind.WAIT_UNTIL_STATEMENT,
                        SyntaxNode.Kind.WAIT_EXPRESSION);
        for (var needle : List.of("ask(n", "ask(2)")) {
            var symbol = symbolAt(analysis, text, needle, 0);
            assertThat(symbol)
                    .extracting(SymbolInfo::kind, SymbolInfo::name, SymbolInfo::type)
                    .containsExactly(SymbolInfo.Kind.FUNCTION, "ask", "coroutine fn(i32) -> i32");
            assertThat(symbol.definition().orElseThrow().startOffset()).isEqualTo(text.indexOf("ask(n"));
        }
        assertThat(symbolAt(analysis, text, "talk(true)", 0))
                .extracting(SymbolInfo::kind, SymbolInfo::name, SymbolInfo::type)
                .containsExactly(SymbolInfo.Kind.FUNCTION, "talk", "coroutine fn(bool)");
        assertThat(symbolAt(analysis, text, "talking.done", 0))
                .extracting(SymbolInfo::kind, SymbolInfo::type)
                .containsExactly(SymbolInfo.Kind.LOCAL, "Coroutine");
        assertThat(membersAt(analysis, text, "talking.done")).containsExactly("done", "cancel");
        assertThat(membersAt(analysis, text, "    as")).contains("talking", "ask", "talk");
    }

    @Test
    void completionsAfterADotListTheMembersOfTheReceiver() {
        var text = """
                import combat;
                struct Point { x: i32, y: i32, fn sum(self) -> i32 { return self.x + self.y; } }
                enum Shape { Circle { radius: f32 }, Dot }
                fn use(p: Point, names: List<string>, gauge: Gauge, handle: Coroutine) {
                    print(p.zz);
                    print(handle.zz);
                    print(names.zz);
                    print(gauge.zz);
                    print(Gauge.zz);
                    print(combat.zz);
                    print(Shape.zz);
                    print(math.zz);
                    print(world.zz);
                    events.zz;
                    events.tick.zz;
                    print("text".zz);
                }
                """;
        var analysis = analyze("members.script", text);

        assertThat(membersAt(analysis, text, "p.zz")).containsExactly("x", "y", "sum");
        assertThat(membersAt(analysis, text, "names.zz"))
                .contains("length", "get", "add", "sortBy")
                .doesNotContain("contains", "toList");
        assertThat(membersAt(analysis, text, "gauge.zz")).containsExactly("doubled");
        assertThat(membersAt(analysis, text, "Gauge.zz")).containsExactly("CAPACITY", "full");
        assertThat(membersAt(analysis, text, "combat.zz")).containsExactly("hit", "Damage", "MAX", "rounds", "answer");
        assertThat(membersAt(analysis, text, "Shape.zz")).containsExactly("Circle", "Dot");
        assertThat(membersAt(analysis, text, "math.zz")).contains("math.pi", "math.tau", "math.sqrt");
        assertThat(membersAt(analysis, text, "world.zz")).containsExactly("world.level");
        assertThat(membersAt(analysis, text, "events.zz")).containsExactly("events.tick");
        assertThat(membersAt(analysis, text, "tick.zz")).containsExactly("raise", "subscribe");
        assertThat(membersAt(analysis, text, "handle.zz")).containsExactly("done", "cancel");
        assertThat(membersAt(analysis, text, "\".zz")).contains("length", "contains", "trim");
        var member = analysis.completionsAt(lineOf(text, "p.zz"), columnOf(text, "p.zz") + 4)
                .getFirst();
        assertThat(member.reference().startOffset()).isEqualTo(text.indexOf("p.zz") + 2);
        assertThat(member.type()).isEqualTo("i32");
    }

    @Test
    void analysingDefinesAndRunsNoClassAndWorksOnAnotherThreadAgainstASnapshot() throws Exception {
        var definitions = vm.definitions();
        var text = "print(\"ran\");\nfn f() -> i32 { return 1; }\n";

        var analysis = CompletableFuture.supplyAsync(() -> engine.analyze(Source.of("quiet.script", text), definitions))
                .get(30, TimeUnit.SECONDS);

        assertThat(analysis.diagnostics()).isEmpty();
        assertThat(symbolAt(analysis, text, "f()", 0).kind()).isEqualTo(SymbolInfo.Kind.FUNCTION);
        assertThat(printed).isEmpty();
        assertThat(vm.inspect().modules()).extracting(Inspection.Module::name).containsExactly("combat");
    }

    @Test
    void anAnalysisIsReadFromSeveralThreadsAtOnce() throws InterruptedException, ExecutionException, TimeoutException {
        var analysis = analyze("game.script", GAME);
        var expected = symbolAt(analysis, "step, y", 0);

        var readers = new ArrayList<CompletableFuture<SymbolInfo>>();
        for (var reader = 0; reader < 4; reader++) {
            readers.add(CompletableFuture.supplyAsync(() -> symbolAt(analysis, "step, y", 0)));
        }

        for (var reader : readers) {
            assertThat(reader.get(30, TimeUnit.SECONDS)).isEqualTo(expected);
        }
    }

    @SuppressWarnings("NullAway")
    @Test
    void analyzeChecksItsArguments() {
        var source = Source.of("game.script", "");
        var other = Engine.builder().build().newVm(printed::add).definitions();

        assertThatThrownBy(() -> engine.analyze(null, vm.definitions()))
                .isExactlyInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> engine.analyze(source, null)).isExactlyInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> engine.analyze(source, other))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("the definitions were taken from a VM of another engine");
        assertThatThrownBy(() -> engine.analyze(Source.of("not valid.script", ""), vm.definitions()))
                .isExactlyInstanceOf(IllegalArgumentException.class);
    }

    private Vm newVm() {
        try {
            var twice = MethodHandles.lookup()
                    .findStatic(SourceAnalysisTest.class, "twice", MethodType.methodType(int.class, int.class));
            var created = engine.newVm(printed::add);
            created.defineFunction("twice", twice);
            created.defineVariable("world.level", ScriptType.I32, 3);
            created.load(Source.of("combat.script", COMBAT));
            return created;
        } catch (ReflectiveOperationException e) {
            throw new LinkageError(e.getMessage(), e);
        }
    }

    /// The host function `twice`.
    static int twice(int value) {
        return value * 2;
    }

    private SourceAnalysis analyze(String name, String text) {
        return engine.analyze(Source.of(name, text), vm.definitions());
    }

    private static void assertSymbol(
            SourceAnalysis analysis,
            String reference,
            SymbolInfo.Kind kind,
            String name,
            String type,
            String declaration) {
        var symbol = symbolAt(analysis, reference, 0);
        assertThat(symbol)
                .extracting(SymbolInfo::kind, SymbolInfo::name, SymbolInfo::type)
                .containsExactly(kind, name, type);
        var definition = symbol.definition().orElseThrow();
        assertThat(definition.sourceName()).isEqualTo("game.script");
        assertThat(definition.startOffset()).isEqualTo(GAME.indexOf(declaration));
    }

    private static void assertForeign(SymbolInfo symbol, SymbolInfo.Kind kind, String type, String declaration) {
        assertThat(symbol).extracting(SymbolInfo::kind, SymbolInfo::type).containsExactly(kind, type);
        assertThat(symbol.module()).contains("combat");
        var definition = symbol.definition().orElseThrow();
        assertThat(definition.sourceName()).isEqualTo("combat.script");
        assertThat(definition.startOffset()).isEqualTo(COMBAT.indexOf(declaration));
    }

    private static void assertHost(
            SourceAnalysis analysis, String reference, SymbolInfo.Kind kind, String name, String type) {
        var symbol = symbolAt(analysis, reference, 0);
        assertThat(symbol)
                .extracting(SymbolInfo::kind, SymbolInfo::name, SymbolInfo::type)
                .containsExactly(kind, name, type);
        assertThat(symbol.definition()).isEmpty();
        assertThat(symbol.module()).isEmpty();
    }

    /// Returns the symbol at the first character of `needle` in [#GAME], `offset` characters into it.
    private static SymbolInfo symbolAt(SourceAnalysis analysis, String needle, int offset) {
        return symbolAt(analysis, GAME, needle, offset);
    }

    private static SymbolInfo symbolAt(SourceAnalysis analysis, String text, String needle, int offset) {
        var at = text.indexOf(needle) + offset;
        assertThat(at).as("'%s' in the source", needle).isGreaterThanOrEqualTo(offset);
        return analysis.symbolAt(lineAt(text, at), columnAt(text, at))
                .orElseThrow(() -> new AssertionError("no symbol at '" + needle + "'"));
    }

    /// Returns the names of the completions at the end of `needle`, which ends with the member being written.
    private static List<String> membersAt(SourceAnalysis analysis, String text, String needle) {
        var end = text.indexOf(needle) + needle.length();
        return analysis.completionsAt(lineAt(text, end), columnAt(text, end)).stream()
                .map(SymbolInfo::name)
                .toList();
    }

    private static int lineOf(String text, String needle) {
        return lineAt(text, text.indexOf(needle));
    }

    private static int columnOf(String text, String needle) {
        return columnAt(text, text.indexOf(needle));
    }

    private static int lineAt(String text, int offset) {
        return (int) text.substring(0, offset)
                        .chars()
                        .filter(character -> character == '\n')
                        .count()
                + 1;
    }

    private static int columnAt(String text, int offset) {
        return offset - text.lastIndexOf('\n', offset - 1);
    }

    private static String textOf(String text, SourceLocation location) {
        return text.substring(location.startOffset(), location.endOffset());
    }

    /// Asserts that every child of `node`, at any depth, lies inside its parent and starts no earlier than its
    /// previous sibling.
    private static void assertNested(SyntaxNode node) {
        var start = node.location().startOffset();
        for (var child : node.children()) {
            assertThat(child.location().startOffset())
                    .as("%s in %s", child.kind(), node.kind())
                    .isGreaterThanOrEqualTo(start)
                    .isGreaterThanOrEqualTo(node.location().startOffset());
            assertThat(child.location().endOffset())
                    .as("%s in %s", child.kind(), node.kind())
                    .isLessThanOrEqualTo(node.location().endOffset());
            start = child.location().startOffset();
            assertNested(child);
        }
    }

    private static List<SyntaxNode.Kind> kindsIn(SyntaxNode node) {
        var kinds = new ArrayList<SyntaxNode.Kind>();
        kinds.add(node.kind());
        for (var child : node.children()) {
            kinds.addAll(kindsIn(child));
        }
        return kinds;
    }
}
