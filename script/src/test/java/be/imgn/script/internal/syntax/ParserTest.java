package be.imgn.script.internal.syntax;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import be.imgn.script.Diagnostic;
import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.syntax.Expression.BinaryExpression;
import be.imgn.script.internal.syntax.Statement.ExpressionStatement;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class ParserTest {

    private List<Diagnostic> diagnostics = List.of();

    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {
                "1 + 2 * 3 ~ (1 + (2 * 3))",
                "1 * 2 + 3 ~ ((1 * 2) + 3)",
                "1 - 2 - 3 ~ ((1 - 2) - 3)",
                "8 / 4 / 2 ~ ((8 / 4) / 2)",
                "7 % 3 * 2 ~ ((7 % 3) * 2)",
                "(1 + 2) * 3 ~ ([(1 + 2)] * 3)",
                "a || b && c ~ (a || (b && c))",
                "a && b || c ~ ((a && b) || c)",
                "flags & mask == 0 ~ ((flags & mask) == 0)",
                "a | b ^ c & d ~ (a | (b ^ (c & d)))",
                "a << 1 & b ~ ((a << 1) & b)",
                "a + 1 >>> 2 ~ ((a + 1) >>> 2)",
                "a >> b >> c ~ ((a >> b) >> c)",
                "~a & -b ~ ((~a) & (-b))",
                "a < b | c ~ (a < (b | c))",
                "a == b && c != d ~ ((a == b) && (c != d))",
                "1 < 2 == true ~ ((1 < 2) == true)",
                "a == b < c ~ (a == (b < c))",
                "1 + 2 < 3 * 4 ~ ((1 + 2) < (3 * 4))",
                "!a && b ~ ((!a) && b)",
                "- -1 ~ (--1)",
                "-x * 2 ~ ((-x) * 2)",
                "!!true ~ (!(!true))",
                "print(1, 2) ~ print(1, 2)",
                "print(1,) ~ print(1)",
                "(print)(1) ~ [print](1)",
                "f()() ~ f()()",
                "a.b.c ~ a.b.c",
                "-x.y ~ (-x.y)",
                "x.y(1).z ~ x.y(1).z",
                "(1.5).isNaN() ~ [1.5].isNaN()",
                "a.b * c.d ~ (a.b * c.d)",
                "\"x${a + 1 * b}y\" ~ \"x${(a + (1 * b))}y\"",
                "\"${a}${\"b${c}\"}\" ~ \"${a}${\"b${c}\"}\"",
                "\"${a}\" + b ~ (\"${a}\" + b)",
                "\"${ {1} }\" ~ \"${{1}}\"",
                "new Hero(\"Aria\") ~ new Hero(\"Aria\")",
                "new Probe() ~ new Probe()",
                "new Counter(1, ) ~ new Counter(1)",
                "new Counter(1).plus(2).value ~ new Counter(1).plus(2).value",
                "-new Counter(1).value ~ (-new Counter(1).value)",
                "new A(new B(a + 1)) ~ new A(new B((a + 1)))",
                "Point { x: 1, y: 2 } ~ Point {x: 1, y: 2}",
                "Point { x, y, } ~ Point {x, y}",
                "Point {} ~ Point {}",
                "Line { head: Point { x }, tail: p } ~ Line {head: Point {x}, tail: p}",
                "shapes.Point { x: a + 1 }.x ~ shapes.Point {x: (a + 1)}.x",
                "-Point { x: 1 }.x * 2 ~ ((-Point {x: 1}.x) * 2)",
                "a == Point { x } ~ (a == Point {x})",
                "f(Point { x }) ~ f(Point {x})"
            })
    void expressionsFollowThePrecedenceTable(String source, String expectedTree) {
        assertThat(SyntaxPrinter.print(parseExpression(source))).isEqualTo(expectedTree);
        assertThat(diagnostics).isEmpty();
    }

    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {
                "-2147483648 ~ -2147483648",
                "- 2147483648 ~ -2147483648",
                "-0x7FFFFFFF ~ -2147483647",
                "-0xFFFFFFFF ~ 1",
                "-5 ~ -5"
            })
    void aMinusDirectlyBeforeAnIntegerLiteralFormsANegativeLiteral(String source, String expectedTree) {
        assertThat(SyntaxPrinter.print(parseExpression(source))).isEqualTo(expectedTree);
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void listLiteralsNestAndTakeATrailingComma() {
        assertThat(SyntaxPrinter.print(parseExpression("[[1, 2], [], [3,],]"))).isEqualTo("#[#[1, 2], #[], #[3]]");
    }

    @Test
    void indexingIsAPostfixOperatorThatChainsWithCallsAndMembers() {
        assertThat(SyntaxPrinter.print(parseExpression("f(x)[i + 1].y[0]"))).isEqualTo("f(x)#[(i + 1)].y#[0]");
    }

    @Test
    void indexingBindsTighterThanUnaryOperators() {
        assertThat(SyntaxPrinter.print(parseExpression("-xs[0] * 2"))).isEqualTo("((-xs#[0]) * 2)");
    }

    @Test
    void aListLiteralCanBeIndexed() {
        assertThat(SyntaxPrinter.print(parseExpression("[1, 2][1]"))).isEqualTo("#[1, 2]#[1]");
    }

    @Test
    void aMapLiteralListsEntriesAndCanBeIndexed() {
        assertThat(SyntaxPrinter.print(parseExpression("[\"a\": 1, b: c + 1,][\"a\"]")))
                .isEqualTo("#[\"a\": 1, b: (c + 1)]#[\"a\"]");
        assertThat(SyntaxPrinter.print(parseExpression("[:]"))).isEqualTo("#[:]");
    }

    @Test
    void aLiteralMixingElementsAndEntriesIsAnError() {
        parse("let l = [1, \"a\": 2];\nlet m = [\"a\": 1, 2];");

        assertThat(diagnostics)
                .extracting(
                        Diagnostic::code,
                        diagnostic -> requireNonNull(diagnostic.location()).line())
                .containsExactly(tuple("E0116", 1), tuple("E0116", 2));
    }

    @Test
    void aLiteralFollowedByACallIsNotFoldedIntoANegativeLiteral() {
        assertThat(SyntaxPrinter.print(parseExpression("-1(2)"))).isEqualTo("(-1(2))");
    }

    @Test
    void anUnterminatedStringDoesNotHideErrorsOnTheNextLine() {
        parse("print(\"abc);\nprint(missing + true);\nprint(2 + );");

        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly("E0002", "E0101");
    }

    @Test
    void theMinimumMagnitudeIsOutOfRangeWhenNotDirectlyNegated() {
        parse("print(-(2147483648));\nprint(x - 2147483648);");

        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly("E0104", "E0104");
    }

    /// A hexadecimal literal holds its 32-bit value, so `0x80000000` is `i32.min`, whose negation does not fit: the
    /// negative literal is reported as a constant expression that traps.
    @Test
    void aNegativeHexadecimalLiteralOfTheMinimumOverflows() {
        parse("print(-0x80000000);\nprint(-0b10000000000000000000000000000000);");

        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly("E0297", "E0297");
    }

    @Test
    void operatorNodesKeepTheSpanOfTheirOperator() {
        var binary = (BinaryExpression) parseExpression("10 +\n 2");

        assertThat(binary.operatorSpan()).isEqualTo(new SourceSpan(3, 4));
        assertThat(binary.span()).isEqualTo(new SourceSpan(0, 7));
    }

    @Test
    void newNeedsATypeNameAndArguments() {
        parse("print(new 1);\nprint(new Hero);\nprint(new Hero(1);");

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly(
                        "expected an identifier, found integer literal",
                        "expected '(', found ')'",
                        "expected ')', found ';'");
    }

    @Test
    void newKeepsTheSpanOfItsTypeName() {
        var construction = (Expression.NewExpression) parseExpression("new  Hero(1)");

        assertThat(construction.typeName()).isEqualTo("Hero");
        assertThat(construction.typeSpan()).isEqualTo(new SourceSpan(5, 9));
        assertThat(construction.span()).isEqualTo(new SourceSpan(0, 12));
    }

    @Test
    void chainedComparisonsAreReportedOnce() {
        parse("print(1 < 2 < 3);\nprint(a == b != c);");

        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly("E0103", "E0103");
        assertThat(requireNonNull(diagnostics.getFirst().location()).column()).isEqualTo(13);
    }

    @Test
    void aMissingExpressionIsReportedAtTheTokenFound() {
        parse("print(1 + );");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("expected an expression, found ')'");
        assertThat(requireNonNull(diagnostics.getFirst().location()).column()).isEqualTo(11);
    }

    @Test
    void aMissingTokenIsReportedAtTheEndOfThePreviousToken() {
        parse("print(1\n;");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("expected ')', found ';'");
        assertThat(requireNonNull(diagnostics.getFirst().location()).line()).isEqualTo(1);
        assertThat(diagnostics.getFirst().location().column()).isEqualTo(8);
    }

    @Test
    void aMissingSemicolonBeforeANewLineDoesNotSwallowTheNextStatement() {
        var module = parse("print(1)\nprint(2 +);");

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly("expected ';', found identifier 'print'", "expected an expression, found ')'");
        assertThat(module.items()).hasSize(1);
    }

    @Test
    void recoveryReportsOneErrorPerStatement() {
        var module = parse("print(1 + );\nprint(2 3);\n;\nprint(4);");

        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly("E0101", "E0102", "E0101");
        assertThat(module.items()).hasSize(1);
    }

    @Test
    void aLexicalErrorSilencesTheParserForItsStatement() {
        parse("print(1 #);\nprint(\"abc);\nprint(2 + 0x);\nprint(3);");

        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly("E0001", "E0002", "E0007");
    }

    @Test
    void laterOperatorsAndKeywordsAreSyntaxErrors() {
        parse("print(1?);\nmodule x;\nprint(_);");

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly(
                        "expected ')', found '?'",
                        "expected an expression, found 'module'",
                        "expected an expression, found '_'");
    }

    @Test
    void aMissingExpressionAtTheEndOfTheFileIsReportedThere() {
        parse("print(1 +");

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly("expected an expression, found end of file");
    }

    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {
                "let x = 1; ~ let x = 1;",
                "let _ = find(1 + 2); ~ let _ = find((1 + 2));",
                "{ let _ = a; } ~ {let _ = a;}",
                "var speed: f32 = 2.0; ~ var speed: f32 = 2.0;",
                "const limit = 1 + 2; ~ const limit = (1 + 2);",
                "const ratio: f32 = 0.5; ~ const ratio: f32 = 0.5;",
                "{ x = 1; } ~ {x = 1;}",
                "{ x += 2; } ~ {x += 2;}",
                "{ 1 } ~ {1}",
                "{ print(1); 2 } ~ {print(1); 2}",
                "{ print(1) } ~ {print(1)}",
                "{ if a { 1 } else { 2 } } ~ {if a {1} else {2}}",
                "{ { 1 } } ~ {{1}}",
                "{ { 1 } print(2); } ~ {{1} print(2);}",
                "if a { 1 } else if b { 2 } else { 3 } ~ if a {1} elif b {2} else {3}",
                "if a == b { } ~ if (a == b) {}",
                "while x < 3 { x += 1; } ~ while (x < 3) {x += 1;}",
                "if f({ 1 }) { } ~ if f({1}) {}",
                "if ({ true }) { } ~ if [{true}] {}",
                "let v = if a { 1 } else { 2 }; ~ let v = if a {1} else {2};",
                "let v = { let t = 1; t }; ~ let v = {let t = 1; t};",
                "for i in 0..10 { print(i); } ~ for i in (0 .. 10) {print(i);}",
                "for i in a + 1..=b * 2 { } ~ for i in ((a + 1) ..= (b * 2)) {}",
                "for i in (0..n) { } ~ for i in [(0 .. n)] {}",
                "for e in items { print(e); } ~ for e in items {print(e);}",
                "for i, e in items { } ~ for i, e in items {}",
                "for _, e in a.b { } ~ for _, e in a.b {}",
                "for i, _ in make() { } ~ for i, _ in make() {}",
                "for _ in 0..3 { } ~ for _ in (0 .. 3) {}",
                "for var e in items { e += 1; } ~ for var e in items {e += 1;}",
                "for i, var e in items { } ~ for i, var e in items {}",
                "for var _ in a.b { } ~ for var _ in a.b {}",
                "for var i, e in items { } ~ for var i, e in items {}",
                "for var i in 0..2 { } ~ for var i in (0 .. 2) {}",
                "while true { break; } ~ while true {break;}",
                "while true { continue; } ~ while true {continue;}",
                "let r = 0..1 < 2; ~ let r = ((0 .. 1) < 2);",
                "let m: Monster? = null; ~ let m: Monster? = null;",
                "var s: string? = s == null; ~ var s: string? = (s == null);",
                "if let m = find(id) { } ~ if let m = find(id) {}",
                "if let _ = a.b { } else { } ~ if let _ = a.b {} else {}",
                "if let Ok(n) = parse(t) { n } ~ if let Ok(n) = parse(t) {n}",
                "if let Err(_) = parse(t) { } ~ if let Err(_) = parse(t) {}",
                "if let x = a == b { } ~ if let x = (a == b) {}",
                "if a { } else if let x = b { } else if c { } ~ if a {} elif let x = b {} elif c {}",
                "let v = if let x = m { x } else { 0 }; ~ let v = if let x = m {x} else {0};",
                "if p == (Point { x }) { } ~ if (p == [Point {x}]) {}",
                "while p != (Point { x: 1 }).y { } ~ while (p != [Point {x: 1}].y) {}",
                "let p = Point { x: if a { 1 } else { 2 } }; ~ let p = Point {x: if a {1} else {2}};"
            })
    void statementsAndBlocksHaveTheExpectedShape(String source, String expectedTree) {
        var module = parse(source);

        assertThat(diagnostics).isEmpty();
        assertThat(module.items()).hasSize(1);
        assertThat(SyntaxPrinter.print(module.items().getFirst())).isEqualTo(expectedTree);
    }

    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            quoteCharacter = '|',
            value = {
                "fn f() { } ~ fn f() {}",
                "export fn update(delta: f32, n: i32) -> f32 { return delta; } ~ "
                        + "export fn update(delta: f32, n: i32) -> f32 {return delta;}",
                "fn f(a: i32,) { return; } ~ fn f(a: i32) {return;}",
                "fn f(a: Monster?, b: string) -> string? { return null; } ~ "
                        + "fn f(a: Monster?, b: string) -> string? {return null;}"
            })
    void functionsHaveTheExpectedShape(String source, String expectedTree) {
        var module = parse(source);

        assertThat(diagnostics).isEmpty();
        assertThat(module.items())
                .singleElement()
                .satisfies(item -> assertThat(SyntaxPrinter.print(item)).isEqualTo(expectedTree));
    }

    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {
                "struct Point { x: f32, y: f32 } ~ struct Point {x: f32, y: f32}",
                "struct Point { x: f32, y: f32, } ~ struct Point {x: f32, y: f32}",
                "struct Hero { hp: i32 = 10 + 1, name: string? = null, home: Point } ~ "
                        + "struct Hero {hp: i32 = (10 + 1), name: string? = null, home: Point}",
                "struct Slot { item: Option<Option<i32>> } ~ struct Slot {item: Option<Option<i32>>}",
                "struct Slot { item: Result<(), Option<Monster?>>? } ~ "
                        + "struct Slot {item: Result<(), Option<Monster?>>?}",
                "struct Money { cents: i32, fn dollars(self) -> i32 { return self.cents / 100; } } ~ "
                        + "struct Money {cents: i32 fn dollars(self) -> i32 {return (self.cents / 100);}}",
                "struct Money { cents: i32 fn add(self, other: Money) -> Money { return other; } fn zero(self) { } } ~ "
                        + "struct Money {cents: i32 fn add(self, other: Money) -> Money {return other;} "
                        + "fn zero(self) {}}",
                "fn f(x: i32, self) { } ~ fn f(x: i32, self) {}"
            })
    void structsHaveTheExpectedShape(String source, String expectedTree) {
        var module = parse(source);

        assertThat(diagnostics).isEmpty();
        assertThat(module.items())
                .singleElement()
                .satisfies(item -> assertThat(SyntaxPrinter.print(item)).isEqualTo(expectedTree));
    }

    /// A type argument list closes on the first `>` of any token that begins with one, which is split.
    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {
                "let x: Option<i32> = y; ~ let x: Option<i32> = y;",
                "let x: Option<i32>= y; ~ let x: Option<i32> = y;",
                "let x: A<B<i32>> = y; ~ let x: A<B<i32>> = y;",
                "let x: A<B<i32>>= y; ~ let x: A<B<i32>> = y;",
                "let x: A<B<C<i32>>> = y; ~ let x: A<B<C<i32>>> = y;",
                "let x: A<B<C<i32>>>= y; ~ let x: A<B<C<i32>>> = y;",
                "let x: A<B<C<D<i32>>>>= y; ~ let x: A<B<C<D<i32>>>> = y;",
                "let x: Result<i32, string>? = y >> 1; ~ let x: Result<i32, string>? = (y >> 1);",
                "let x: () = y; ~ let x: () = y;"
            })
    void typeArgumentsCloseOnTheFirstGreaterSign(String source, String expectedTree) {
        var module = parse(source);

        assertThat(diagnostics).isEmpty();
        assertThat(SyntaxPrinter.print(module.items().getFirst())).isEqualTo(expectedTree);
    }

    /// A count of ticks: `ticks` or `tick` after the operand of `wait`, which stay names everywhere else, even as
    /// the operand itself.
    @ParameterizedTest
    @CsvSource(
            delimiter = '~',
            value = {
                "wait 30 ticks; ~ wait 30 ticks;",
                "wait 1 tick; ~ wait 1 ticks;",
                "wait n + 1 ticks; ~ wait (n + 1) ticks;",
                "wait ticks ticks; ~ wait ticks ticks;",
                "wait tick; ~ wait tick;",
                "wait ticks; ~ wait ticks;",
                "wait 0.5; ~ wait 0.5;",
                "let ticks = tick; ~ let ticks = tick;"
            })
    void aWaitCountsTicksWithTheWordAfterItsOperand(String source, String expectedTree) {
        var module = parse(source);

        assertThat(diagnostics).isEmpty();
        assertThat(SyntaxPrinter.print(module.items().getFirst())).isEqualTo(expectedTree);
    }

    /// Function types (milestone 6 design 1.1): `->` binds to the right, a `?` after the parameters makes the
    /// function type nullable, and one after the result makes the result nullable.
    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {
                "let f: fn(i32) -> i32 = g; ~ let f: fn(i32) -> i32 = g;",
                "let f: fn() = g; ~ let f: fn() = g;",
                "let f: fn(i32, string?,) -> bool = g; ~ let f: fn(i32, string?) -> bool = g;",
                "let f: fn(i32) -> fn(f32) -> bool = g; ~ let f: fn(i32) -> (fn(f32) -> bool) = g;",
                "let f: fn(fn(i32) -> i32) -> i32 = g; ~ let f: fn(fn(i32) -> i32) -> i32 = g;",
                "let f: fn()? = g; ~ let f: fn()? = g;",
                "let f: fn(i32)? -> i32 = g; ~ let f: fn(i32)? -> i32 = g;",
                "let f: fn() -> i32? = g; ~ let f: fn() -> i32? = g;",
                "let f: List<fn(i32) -> i32> = g; ~ let f: List<fn(i32) -> i32> = g;",
                "let f: Map<string, fn()>= g; ~ let f: Map<string, fn()> = g;"
            })
    void functionTypesHaveTheExpectedShape(String source, String expectedTree) {
        var module = parse(source);

        assertThat(diagnostics).isEmpty();
        assertThat(SyntaxPrinter.print(module.items().getFirst())).isEqualTo(expectedTree);
    }

    /// A lambda is a primary expression (milestone 6 design 1.2): parameters with optional types, an optional
    /// result, and a block body.
    @Test
    void aLambdaWithABlockBodyIsAnExpression() {
        var module = parse("let f = fn(x: i32, y) -> i32 { return x; };");

        assertThat(diagnostics).isEmpty();
        var declaration = (Statement.VariableDeclaration) module.items().getFirst();
        var lambda = (Expression.Lambda) declaration.initializer();
        assertThat(lambda.parameters())
                .extracting(Expression.LambdaParameter::name)
                .containsExactly("x", "y");
        assertThat(lambda.parameters().get(1).type()).isNull();
        assertThat(lambda.resultType()).isNotNull();
        assertThat(lambda.blockBody()).isTrue();
        assertThat(lambda.span()).isEqualTo(new SourceSpan(8, 42));
    }

    /// An expression body extends as far to the right as possible (milestone 6 design 1.2 rule 3).
    @Test
    void anExpressionBodyExtendsAsFarAsPossible() {
        var lambda = (Expression.Lambda) parseExpression("fn(x: i32) => x == 1 || x == 2");

        assertThat(diagnostics).isEmpty();
        assertThat(lambda.blockBody()).isFalse();
        assertThat(lambda.body()).isInstanceOf(BinaryExpression.class);
        assertThat(((BinaryExpression) lambda.body()).operator()).isEqualTo(BinaryOperator.OR);
    }

    /// A lambda in parentheses can be called where it is written.
    @Test
    void aParenthesizedLambdaCanBeCalled() {
        var call = (Expression.CallExpression) parseExpression("(fn() => 1)()");

        assertThat(diagnostics).isEmpty();
        assertThat(((Expression.ParenthesizedExpression) call.callee()).inner()).isInstanceOf(Expression.Lambda.class);
    }

    /// At the start of a statement, `fn name(` is a misplaced declaration (E0106), while `fn(` starts a lambda
    /// (milestone 6 design 1.2 rule 4).
    @Test
    void fnFollowedByANameInABlockIsStillAMisplacedDeclaration() {
        parse("{ fn(x: i32) => x; fn g() {} }");

        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly("E0106");
    }

    /// A lambda without `=>` or a block is a syntax error.
    @Test
    void aLambdaNeedsABody() {
        parse("let f = fn(x: i32) x;");

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .first()
                .asString()
                .contains("'=>' or '{'");
    }

    @Test
    void aSplitTokenKeepsTheSpansOfItsPieces() {
        var module = parse("let x: A<B<i32>>= y;");

        var declaration = (Statement.VariableDeclaration) module.items().getFirst();
        var outer = (TypeSyntax.Named) requireNonNull(declaration.type());
        var inner = (TypeSyntax.Named) outer.arguments().getFirst();
        assertThat(inner.span()).isEqualTo(new SourceSpan(9, 15));
        assertThat(outer.span()).isEqualTo(new SourceSpan(7, 16));
    }

    @Test
    void aFunctionMayReturnATypeWithArguments() {
        var module = parse("fn f(a: Option<i32>) -> Result<(), string> { }");

        assertThat(diagnostics).isEmpty();
        assertThat(SyntaxPrinter.print(module.items().getFirst()))
                .isEqualTo("fn f(a: Option<i32>) -> Result<(), string> {}");
    }

    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {
                "{ struct P { x: i32 } print(1); } ~ {print(1);}",
                "fn f() { struct P { x: i32 } print(1); } ~ fn f() {print(1);}",
                "{ export struct P { x: i32 } print(1); } ~ {print(1);}",
                "{ export global struct P { x: i32 } print(1); } ~ {print(1);}"
            })
    void aStructInsideABlockIsReportedAndSkipped(String source, String expectedTree) {
        var module = parse(source);

        assertThat(diagnostics).hasSize(1);
        assertThat(module.items())
                .singleElement()
                .satisfies(item -> assertThat(SyntaxPrinter.print(item)).isEqualTo(expectedTree));
    }

    @Test
    void aStructInsideABlockIsReportedAsATypeNotAtTheTopLevel() {
        parse("{ struct P { x: i32 } }");

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly("types can only be declared at the top level of a module");
    }

    @Test
    void aStructInASnippetIsReportedAndSkipped() {
        var snippet = parseSnippet("struct P { x: i32 }\n1");

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly("types can only be declared at the top level of a module");
        assertThat(snippet.body().trailingExpression()).isNotNull();
    }

    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {
                "enum Direction { North, South } ~ enum Direction {North, South}",
                "enum Direction { North, South, } ~ enum Direction {North, South}",
                "enum Outcome { Hit { damage: i32, critical: bool, }, Heal(i32), Miss } ~ "
                        + "enum Outcome {Hit {damage: i32, critical: bool}, Heal(i32), Miss}",
                "enum Shape { Rectangle(f32, f32,), Named(string?, Option<i32>) } ~ "
                        + "enum Shape {Rectangle(f32, f32), Named(string?, Option<i32>)}",
                "enum Outcome { Miss fn isMiss(self) -> bool { return true; } } ~ "
                        + "enum Outcome {Miss fn isMiss(self) -> bool {return true;}}",
                "enum Outcome { Miss, fn isMiss(self) -> bool { return true; } } ~ "
                        + "enum Outcome {Miss fn isMiss(self) -> bool {return true;}}"
            })
    void enumsHaveTheExpectedShape(String source, String expectedTree) {
        var module = parse(source);

        assertThat(diagnostics).isEmpty();
        assertThat(module.items())
                .singleElement()
                .satisfies(item -> assertThat(SyntaxPrinter.print(item)).isEqualTo(expectedTree));
    }

    @Test
    void aPositionalFieldIsNamedByItsPositionAndSpansItsType() {
        var module = parse("enum Shape { Rectangle(f32, string?) }");

        var variant = ((EnumDeclaration) module.items().getFirst()).variants().getFirst();
        assertThat(variant.form()).isEqualTo(VariantForm.POSITIONAL);
        assertThat(variant.fields()).extracting(FieldDeclaration::name).containsExactly("0", "1");
        assertThat(variant.fields().get(1).nameSpan())
                .isEqualTo(variant.fields().get(1).type().span());
    }

    @Test
    void anEnumWithoutVariantsIsReportedAndKept() {
        var module = parse("enum Empty { }");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("'Empty' needs at least one variant");
        assertThat(SyntaxPrinter.print(module.items().getFirst())).isEqualTo("enum Empty {}");
    }

    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {
                "enum E { A, B { } } print(1); ~ expected an identifier, found '}'",
                "enum E { A, B() } print(1); ~ expected an identifier, found ')'",
                "enum E { A, B { x: i32 = 1 } } print(1); ~ expected '}', found '='"
            })
    void aVariantWithASyntaxErrorKeepsTheEnumBrokenWithTheVariantsBeforeIt(String source, String message) {
        var module = parse(source);

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly(message);
        assertThat(module.items()).hasSize(2);
        assertThat(SyntaxPrinter.print(module.items().getFirst())).isEqualTo("enum E {A} <broken>");
    }

    @Test
    void anEnumMissingItsClosingBraceEndsBeforeTheNextDeclaration() {
        var module = parse("enum E { A\nenum F { B }");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("expected '}', found 'enum'");
        assertThat(module.items()).hasSize(2);
    }

    @Test
    void anExportedEnumIsKeptAsExported() {
        var module = parse("export enum E { A }");

        assertThat(diagnostics).isEmpty();
        assertThat(SyntaxPrinter.print(module.items().getFirst())).isEqualTo("export enum E {A}");
    }

    @Test
    void anEnumInABlockIsReportedAndSkipped() {
        var module = parse("{ enum E { A, B } print(1); }");

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly("types can only be declared at the top level of a module");
        assertThat(SyntaxPrinter.print(module.items().getFirst())).isEqualTo("{print(1);}");
    }

    /// A declared handler (milestone 6 design 9.2): `on`, a dotted path, lambda parameters, each type optional,
    /// and a block.
    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {
                "on tick(dt) { print(dt); } ~ on tick(dt) {print(dt);}",
                "on entityHit(target, damage: i32) { } ~ on entityHit(target, damage: i32) {}",
                "on player.enteredArea(area: string,) { return; } ~ on player.enteredArea(area: string) {return;}",
                "on started() { } ~ on started() {}"
            })
    void handlersHaveTheExpectedShape(String source, String expectedTree) {
        var module = parse(source);

        assertThat(diagnostics).isEmpty();
        assertThat(module.items())
                .singleElement()
                .satisfies(item -> assertThat(SyntaxPrinter.print(item)).isEqualTo(expectedTree));
    }

    /// A handler with a syntax error in its parameters is kept broken, so that its parameter count reports
    /// nothing.
    @Test
    void aHandlerWithASyntaxErrorInItsParametersIsKeptBroken() {
        var module = parse("on tick(dt i32) { }\nprint(1);");

        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly("E0102");
        assertThat(module.items()).hasSize(2);
        assertThat(SyntaxPrinter.print(module.items().getFirst())).isEqualTo("on tick() <broken> {}");
    }

    /// A handler in a block, a function or a snippet is reported (E0118) and skipped up to its closing brace.
    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {
                "{ on tick(dt) { print(dt); } print(1); } ~ {print(1);}",
                "fn f() { on tick(dt) { } print(1); } ~ fn f() {print(1);}"
            })
    void aHandlerInsideABlockIsReportedAndSkipped(String source, String expectedTree) {
        var module = parse(source);

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly("event handlers can only be declared at the top level of a module");
        assertThat(module.items())
                .singleElement()
                .satisfies(item -> assertThat(SyntaxPrinter.print(item)).isEqualTo(expectedTree));
    }

    @Test
    void aHandlerInASnippetIsReportedAndSkipped() {
        var snippet = parseSnippet("on tick(dt) { }\n1");

        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly("E0118");
        assertThat(snippet.body().trailingExpression()).isNotNull();
    }

    /// `on` is a keyword: no name can be `on`.
    @Test
    void onIsAKeyword() {
        parse("let on = 1;");

        assertThat(diagnostics).isNotEmpty();
    }

    @Test
    void aStructWithoutFieldsIsReportedAndKept() {
        var module = parse("struct Empty { }");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("'Empty' needs at least one field");
        assertThat(SyntaxPrinter.print(module.items().getFirst())).isEqualTo("struct Empty {}");
    }

    @Test
    void aStructWithASyntaxErrorIsKeptBrokenWithTheFieldsBeforeTheError() {
        var module = parse("struct P { a: i32, b i32, c: { } }\nprint(1);");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("expected ':', found identifier 'i32'");
        assertThat(module.items()).hasSize(2);
        assertThat(SyntaxPrinter.print(module.items().getFirst())).isEqualTo("struct P {a: i32} <broken>");
    }

    @Test
    void aMethodWithASyntaxErrorIsKeptBrokenWithTheStructAndTheOtherMethods() {
        var module = parse("struct P { a: i32\n    fn m(self x) { }\n    fn n(self) { }\n}\nprint(1);");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("expected ')', found identifier 'x'");
        assertThat(module.items()).hasSize(2);
        assertThat(SyntaxPrinter.print(module.items().getFirst()))
                .isEqualTo("struct P {a: i32 fn m(self) <broken> {} fn n(self) {}}");
    }

    /// Operator definitions follow the fields or variants, among the methods (milestone 4 design 5).
    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {
                "struct M { c: i32 operator +(self, o: M) -> M { return o; } } ~ "
                        + "struct M {c: i32 operator +(self, o: M) -> M {return o;}}",
                "struct M { c: i32 operator -(self) -> M { return self; } fn f(self) { } "
                        + "operator <(a: M, self) -> bool { return true; } } ~ "
                        + "struct M {c: i32 fn f(self) {} operator -(self) -> M {return self;} "
                        + "operator <(a: M, self) -> bool {return true;}}",
                "struct M { c: i32, operator *(self, f: f32) -> M { return self; } } ~ "
                        + "struct M {c: i32 operator *(self, f: f32) -> M {return self;}}",
                "enum E { A, B operator %(self, o: E) -> E { return o; } } ~ "
                        + "enum E {A, B operator %(self, o: E) -> E {return o;}}",
                "struct M { c: i32 operator /(self, o: M, p: M) -> M { return o; } } ~ "
                        + "struct M {c: i32 operator /(self, o: M, p: M) -> M {return o;}}"
            })
    void operatorDefinitionsHaveTheExpectedShape(String source, String expectedTree) {
        var module = parse(source);

        assertThat(diagnostics).isEmpty();
        assertThat(module.items())
                .singleElement()
                .satisfies(item -> assertThat(SyntaxPrinter.print(item)).isEqualTo(expectedTree));
    }

    @Test
    void anOperatorDefinitionKeepsTheSpanOfItsOperator() {
        var module = parse("struct M { c: i32 operator *(self, f: f32) -> M { return self; } }");

        var struct = (StructDeclaration) module.items().getFirst();
        var operator = struct.operators().getFirst();
        assertThat(operator.operator()).isEqualTo(TokenKind.STAR);
        assertThat(operator.operatorSpan()).isEqualTo(new SourceSpan(18, 28));
        assertThat(operator.span()).isEqualTo(new SourceSpan(18, 64));
    }

    @Test
    void anOperatorThatCannotBeDefinedIsReportedAndDroppedWithTheStructKept() {
        var module =
                parse("struct M { c: i32\n    operator ==(self, o: M) -> bool { return true; }\n    fn f(self) { }\n}");

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly("expected '+', '-', '*', '/', '%' or '<', found '=='");
        assertThat(SyntaxPrinter.print(module.items().getFirst())).isEqualTo("struct M {c: i32 fn f(self) {}}");
    }

    @Test
    void anOperatorDefinitionNeedsItsReturnType() {
        var module = parse("struct M { c: i32\n    operator +(self, o: M) { }\n}");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("expected '->', found '{'");
        assertThat(SyntaxPrinter.print(module.items().getFirst()))
                .isEqualTo("struct M {c: i32 operator +(self, o: M) <broken> {}}");
    }

    @Test
    void anOperatorDefinitionWithABrokenHeaderKeepsItsBody() {
        var module = parse("struct M { c: i32\n    operator +(self o) -> M { return 1 + ; }\n}");

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly("expected ')', found identifier 'o'", "expected an expression, found ';'");
        assertThat(module.items()).hasSize(1);
    }

    @Test
    void aStructMissingItsClosingBraceEndsBeforeTheNextDeclaration() {
        var module = parse("struct P { a: i32\nfn f() { }");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("expected '}', found 'fn'");
        assertThat(module.items()).hasSize(2);
    }

    @Test
    void anExportedStructIsKeptAsExported() {
        var module = parse("export struct P { a: i32 }");

        assertThat(diagnostics).isEmpty();
        assertThat(SyntaxPrinter.print(module.items().getFirst())).isEqualTo("export struct P {a: i32}");
    }

    @Test
    void aBrokenHeaderKeepsTheFunctionAndItsBody() {
        var module = parse("fn f(x i32) { print(x); }\nprint(1);");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("expected ':', found identifier 'i32'");
        assertThat(module.items()).hasSize(2);
        assertThat(SyntaxPrinter.print(module.items().getFirst())).isEqualTo("fn f() <broken> {print(x);}");
    }

    @Test
    void aBrokenHeaderWithoutBodyResumesAtTheNextDeclaration() {
        var module = parse("fn f(x: \nfn g() { }");

        assertThat(diagnostics).hasSize(1);
        assertThat(module.items()).hasSize(2);
    }

    @Test
    void aFunctionInsideABlockIsReportedAndSkipped() {
        var module = parse("{\n    fn g() { let x = ; }\n    print(1);\n}");

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly("functions can only be declared at the top level of a module");
        assertThat(SyntaxPrinter.print(module.items().getFirst())).isEqualTo("{print(1);}");
    }

    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {
                "export fn f() { } ~ export fn f() {}",
                "export struct P { a: i32 } ~ export struct P {a: i32}",
                "export enum E { A, B } ~ export enum E {A, B}",
                "export const c = 1; ~ export const c = 1;",
                "export let x: i32 = 1; ~ export let x: i32 = 1;",
                "export var y = 2; ~ export var y = 2;",
                "export global fn f() { } ~ export global fn f() {}",
                "export global struct P { a: i32 } ~ export global struct P {a: i32}",
                "export global enum E { A, B } ~ export global enum E {A, B}",
                "export global const c = 1; ~ export global const c = 1;",
                "export global let x: i32 = 1; ~ export global let x: i32 = 1;",
                "export global var y = 2; ~ export global var y = 2;",
                "fn g() { } ~ fn g() {}",
                "struct Q { a: i32 } ~ struct Q {a: i32}",
                "const d = 1; ~ const d = 1;",
                "var z = 2; ~ var z = 2;"
            })
    void everyKindOfDeclarationCanBeExported(String text, String printed) {
        var module = parse(text);

        assertThat(diagnostics).isEmpty();
        assertThat(module.items()).hasSize(1);
        assertThat(SyntaxPrinter.print(module.items().getFirst())).isEqualTo(printed);
    }

    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {
                "import combat; ~ import combat;",
                "import inventory as inv; ~ import inventory as inv;",
                "from combat import hit; ~ from combat import hit;",
                "from combat import hit, Damage; ~ from combat import hit, Damage;",
                "import monsters.skeleton; ~ import monsters.skeleton;",
                "import monsters.undead.skeleton as bones; ~ import monsters.undead.skeleton as bones;",
                "from monsters.skeleton import Skeleton, spawn; ~ from monsters.skeleton import Skeleton, spawn;"
            })
    void everyFormOfImportParses(String text, String printed) {
        var module = parse(text);

        assertThat(diagnostics).isEmpty();
        assertThat(module.items()).hasSize(1);
        assertThat(SyntaxPrinter.print(module.items().getFirst())).isEqualTo(printed);
    }

    /// A module import binds the last segment of the module's path, written where that segment is.
    @Test
    void aModuleImportBindsTheLastSegmentOfItsPath() {
        var module = parse("import monsters.skeleton;");

        assertThat(diagnostics).isEmpty();
        var declaration = (ImportDeclaration.ModuleImport) module.items().getFirst();
        assertThat(declaration.moduleName()).isEqualTo("monsters.skeleton");
        assertThat(declaration.moduleSpan()).isEqualTo(new SourceSpan(7, 24));
        assertThat(declaration.boundName()).isEqualTo("skeleton");
        assertThat(declaration.boundNameSpan()).isEqualTo(new SourceSpan(16, 24));
    }

    @Test
    void importsBeforeEveryOtherItemAreNotReported() {
        var module = parse("import a;\nfrom b import c;\nimport d as e;\nprint(1);");

        assertThat(diagnostics).isEmpty();
        assertThat(module.items()).hasSize(4);
    }

    /// An import after another item is reported and kept, so that the names it binds report nothing more.
    @ParameterizedTest
    @ValueSource(strings = {"let x = 1;\nimport a;", "fn f() { }\nfrom a import b;", "struct P { a: i32 }\nimport a;"})
    void anImportAfterAnotherItemIsReportedAndKept(String text) {
        var module = parse(text);

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly("imports must come before every other item of a module");
        assertThat(requireNonNull(diagnostics.getFirst().location()).line()).isEqualTo(2);
        assertThat(module.items()).hasSize(2);
        assertThat(module.items().getLast()).isInstanceOf(ImportDeclaration.class);
    }

    @Test
    void anImportInABlockIsReportedAndSkipped() {
        var module = parse("{\n    import a;\n    print(1);\n}");

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly("imports must come before every other item of a module");
        assertThat(SyntaxPrinter.print(module.items().getFirst())).isEqualTo("{print(1);}");
    }

    @Test
    void anImportInASnippetIsReported() {
        var snippet = parseSnippet("import a;");

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly("imports must come before every other item of a module");
        assertThat(snippet.body().statements()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {
                "let s: inv.Slot = x; ~ let s: inv.Slot = x;",
                "let s: List<inv.Slot> = x; ~ let s: List<inv.Slot> = x;",
                "let s: Option<a.Pair<i32>> = x; ~ let s: Option<a.Pair<i32>> = x;",
                "let f: fn(a.Hit) -> b.Outcome = x; ~ let f: fn(a.Hit) -> b.Outcome = x;"
            })
    void aTypeNamedWithItsModuleParses(String text, String printed) {
        var module = parse(text);

        assertThat(diagnostics).isEmpty();
        assertThat(SyntaxPrinter.print(module.items().getFirst())).isEqualTo(printed);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "import;",
                "import a.;",
                "import a..b;",
                "import .a;",
                "from a. import b;",
                "import a.fn;",
                "from a import;",
                "from a hit;",
                "import a as;",
                "from a import b as c;"
            })
    void aBrokenImportIsReported(String text) {
        parse(text);

        assertThat(diagnostics).isNotEmpty();
    }

    @Test
    void anExportedDeclarationSpansFromItsExport() {
        var module = parse("export var y = 2;");

        assertThat(module.items().getFirst().span()).isEqualTo(new SourceSpan(0, 17));
    }

    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {
                "export print(2); ~ print(2);",
                "export x = 1; ~ x = 1;",
                "export let _ = 1; ~ let _ = 1;",
                "export if true { print(1); } ~ if true {print(1);}",
                "export global print(2); ~ print(2);",
                "export export fn f() { } ~ export fn f() {}"
            })
    void anExportedStatementIsReportedAndKept(String text, String printed) {
        var module = parse(text);

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly("only declarations of functions, types, constants and variables can be exported");
        assertThat(requireNonNull(diagnostics.getFirst().location()).column()).isEqualTo(1);
        assertThat(module.items()).hasSize(1);
        assertThat(SyntaxPrinter.print(module.items().getFirst())).isEqualTo(printed);
    }

    @Test
    void anExportedStatementReportsNothingMoreAndTheNextItemParses() {
        var module = parse("export print(1);\nprint(2);");

        assertThat(diagnostics).hasSize(1);
        assertThat(module.items()).hasSize(2);
    }

    @Test
    void anExportInABlockIsReportedAndItsVariableStaysDeclared() {
        var module = parse("{\n    export let x = 1;\n    print(x);\n}");

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly("only declarations of functions, types, constants and variables can be exported");
        // The variable stays declared, so that its uses report nothing more.
        assertThat(SyntaxPrinter.print(module.items().getFirst())).isEqualTo("{let x = <error>; print(x);}");
    }

    @Test
    void aMissingBraceIsReportedOnceForAllTheBlocksItLeavesOpen() {
        var module = parse("fn f() {\n    if true {\n        print(1);\nfn g() { }");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("expected '}', found 'fn'");
        assertThat(module.items()).hasSize(2);
    }

    @Test
    void rangesCannotBeChained() {
        parse("for i in 0..1..2 { }");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("ranges cannot be chained");
    }

    @Test
    void aForLoopVariableIsANameOrUnderscoreAfterAnOptionalVar() {
        parse("for var var in items { }");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("expected an identifier, found 'var'");
    }

    @Test
    void theVarOfALoopVariableMarksItAsAnAlias() {
        var module = parse("for i, var e in items { }");

        var loop = (Statement.ForStatement) module.items().getFirst();
        assertThat(loop.element().alias()).isTrue();
        assertThat(loop.element().name()).isEqualTo("e");
        assertThat(loop.element().span().start()).isEqualTo(7);
        assertThat(requireNonNull(loop.index()).alias()).isFalse();
    }

    @Test
    void aForLoopTakesAtMostTwoNames() {
        parse("for i, j, e in items { }");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("expected 'in', found ','");
    }

    @Test
    void anElseIfChainIsOneNode() {
        var module = parse("if a { } else if b { } else if c { } else { }");

        var ifExpression = ((Statement.IfStatement) module.items().getFirst()).ifExpression();
        assertThat(ifExpression.arms()).hasSize(3);
        assertThat(ifExpression.elseBlock()).isNotNull();
    }

    /// In a condition, a `{` after a path opens the body: `Point` is a name, `{ x }` the body, and `{ }` a block
    /// statement after the `if` (milestone 4 design 1.2).
    @Test
    void aBraceAfterAPathInAConditionOpensTheBody() {
        var module = parse("if p == Point { x } { }");

        assertThat(diagnostics).isEmpty();
        assertThat(module.items()).extracting(SyntaxPrinter::print).containsExactly("if (p == Point) {x}", "{}");
    }

    /// A `{` whose first field cannot start a body makes a construction in a condition: it is reported once (E0115)
    /// and read as if it were in parentheses.
    @Test
    void aConstructionInAConditionIsReportedOnceAndReadAsMeant() {
        var module = parse("if p == Point { x: 0, y } { }\nwhile p == Point { x, y: 1 } { }");

        assertThat(diagnostics)
                .extracting(diagnostic -> diagnostic.code() + " at "
                        + requireNonNull(diagnostic.location()).startOffset())
                .containsExactly("E0115 at 8", "E0115 at 41");
        assertThat(module.items())
                .extracting(SyntaxPrinter::print)
                .containsExactly("if (p == Point {x: 0, y}) {}", "while (p == Point {x, y: 1}) {}");
    }

    @Test
    void aConstructionKeepsTheSpansOfItsPathAndFieldNames() {
        var construction = (Expression.ConstructionExpression) parseExpression("Point { x: 1, y }");

        assertThat(construction.span()).isEqualTo(new SourceSpan(0, 17));
        assertThat(construction.path().span()).isEqualTo(new SourceSpan(0, 5));
        assertThat(construction.initializers())
                .extracting(FieldInitializer::nameSpan)
                .containsExactly(new SourceSpan(8, 9), new SourceSpan(14, 15));
    }

    @Test
    void aConstructionNeedsFieldNamesAndItsClosingBrace() {
        parse("let a = Point { 1 };\nlet b = Point { x: 1;");

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly("expected an identifier, found integer literal", "expected '}', found ';'");
    }

    @Test
    void onlyAPathStartsAConstruction() {
        parse("let a = f() { x };");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("expected ';', found '{'");
    }

    @Test
    void theScrutineeOfAnIfLetEndsBeforeTheBlock() {
        parse("if let x = y { } if let x = ({ y }) { }");

        assertThat(diagnostics).isEmpty();
    }

    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {
                "x ~ x",
                "_ ~ _",
                "1 ~ 1",
                "-1 ~ -1",
                "-2147483648 ~ -2147483648",
                "0x10 ~ 16",
                "1.5 ~ 1.5",
                "-0.0 ~ -0.0",
                "true ~ true",
                "\"north\" ~ \"north\"",
                "null ~ null",
                "i32.max ~ i32.max",
                "-f32.infinity ~ -f32.infinity",
                "1..=5 ~ (1 ..= 5)",
                "0.0..1.0 ~ (0.0 .. 1.0)",
                "\"a\"..=\"m\" ~ (\"a\" ..= \"m\")",
                "i32.min..-1 ~ (i32.min .. -1)",
                "0..=i32.max ~ (0 ..= i32.max)",
                "Hero hero ~ Hero hero",
                "Hero _ ~ Hero _",
                "string s ~ string s",
                "Option<Option<i32>> o ~ Option<Option<i32>> o",
                "Direction.NORTH ~ Direction.NORTH",
                "a.b ~ a.b",
                "Point { x, y: 0.0, .. } ~ Point {x, y: 0.0, ..}",
                "Point { .. } ~ Point {..}",
                "Point {} ~ Point {}",
                "Outcome.Hit { damage, } ~ Outcome.Hit {damage}",
                "Point { x: Some(Hero h), y } ~ Point {x: Some(Hero h), y}",
                "Some(Some(x)) ~ Some(Some(x))",
                "Ok() ~ Ok()",
                "Hit(a, b,) ~ Hit(a, b)",
                "Outcome.Heal(_) ~ Outcome.Heal(_)",
                "a | b | c ~ (a | b | c)",
                "Ok(text) | Err(text) ~ (Ok(text) | Err(text))",
                "Some(1 | 2) ~ Some((1 | 2))",
                "Line { head: Point { x: 0, .. }, .. } ~ Line {head: Point {x: 0, ..}, ..}"
            })
    void everyPatternFormParses(String pattern, String expectedPattern) {
        var module = parse("if let " + pattern + " = x { }");

        assertThat(diagnostics).isEmpty();
        assertThat(SyntaxPrinter.print(module.items().getFirst())).isEqualTo("if let " + expectedPattern + " = x {}");
    }

    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {
                "match x { 1 => a, _ => b } ~ match x {1 => a, _ => b}",
                "match x { 1 => a, _ => b, } ~ match x {1 => a, _ => b}",
                "match x { 1 => { a } _ => { b } } ~ match x {1 => {a}, _ => {b}}",
                "match x { 1 => { a }, _ => b } ~ match x {1 => {a}, _ => b}",
                "match x { n if n > 0 => n, _ => 0 } ~ match x {n if (n > 0) => n, _ => 0}",
                "match x { p if p == Point { x } => 1 } ~ match x {p if (p == Point {x}) => 1}",
                "match x { Point { x, .. } => x } ~ match x {Point {x, ..} => x}",
                "match x { } ~ match x {}",
                "match (Point { x }) { _ => 1 } ~ match [Point {x}] {_ => 1}",
                "match a + 1 { _ => 1 } ~ match (a + 1) {_ => 1}",
                "match x { _ => match y { _ => 1 } } ~ match x {_ => match y {_ => 1}}",
                "let v = match x { _ => 1 }; ~ let v = match x {_ => 1};",
                "print(match x { _ => 1 }); ~ print(match x {_ => 1});",
                "if match x { _ => true } { } ~ if match x {_ => true} {}",
                "{ match x { _ => 1 } } ~ {match x {_ => 1}}",
                "{ match x { _ => f() } print(1); } ~ {match x {_ => f()} print(1);}"
            })
    void matchExpressionsHaveTheExpectedShape(String source, String expectedTree) {
        var module = parse(source);

        assertThat(diagnostics).isEmpty();
        assertThat(module.items()).hasSize(1);
        assertThat(SyntaxPrinter.print(module.items().getFirst())).isEqualTo(expectedTree);
    }

    @Test
    void aMatchStartingAStatementIsAStatementWithoutSemicolon() {
        var module = parse("match x { _ => f() }\nprint(1);");

        assertThat(diagnostics).isEmpty();
        assertThat(module.items()).hasSize(2).first().isInstanceOf(Statement.MatchStatement.class);
    }

    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {
                "match x { _ => { a } + 1 } ~ expected a pattern, found '+'",
                "match x { 1 => a 2 => b } ~ expected ',' or '}', found integer literal",
                "match x { 1 a } ~ expected '=>', found identifier 'a'",
                "match Point { x } { } ~ expected '=>', found '}'",
                "match speed; ~ expected '{', found ';'",
                "if let = x { } ~ expected a pattern, found '='",
                "if let 1 { } ~ expected '=', found '{'",
                "if let \"a${b}\" = x { } ~ expected a pattern, found interpolated string",
                "if let -x = y { } ~ expected a number, found identifier 'x'",
                "if let 2147483648 = y { } ~ integer literal '2147483648' is out of range for 'i32'",
                "if let 1.. = y { } ~ expected a pattern, found '='",
                "if let Hero<i32> = y { } ~ expected an identifier, found '='",
                "if let Point { x y } = p { } ~ expected ':', ',' or '}', found identifier 'y'",
                "if let Point { x: 1 y } = p { } ~ expected ',' or '}', found identifier 'y'",
                "if let Point { 1 } = p { } ~ expected an identifier, '..' or '}', found integer literal",
                "if let Point { .., x } = p { } ~ expected '}', found ','",
                "if let Some(x = y { } ~ expected ')', found '='"
            })
    void malformedPatternsAndMatchesAreReportedOnce(String source, String message) {
        parse(source);

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly(message);
    }

    @Test
    void aMissingPatternIsReportedAfterThePreviousToken() {
        parse("if let = x { }");

        assertThat(diagnostics).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo("E0111");
            assertThat(requireNonNull(diagnostic.location()).column()).isEqualTo(7);
        });
    }

    @Test
    void aBlockMistakenForAStructPatternIsSkippedToItsClosingBrace() {
        var module = parse("if let text {\n    print(1);\n}\nprint(2);");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("expected ':', ',' or '}', found '('");
        assertThat(module.items())
                .singleElement()
                .satisfies(item -> assertThat(SyntaxPrinter.print(item)).isEqualTo("print(2);"));
    }

    @Test
    void aMatchWithAnErrorInItsArmsIsSkippedToItsClosingBrace() {
        var module = parse("{\n    match x {\n        + => 1,\n        _ => { 2 }\n    }\n    print(1);\n}");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("expected a pattern, found '+'");
        assertThat(module.items())
                .singleElement()
                .satisfies(item -> assertThat(SyntaxPrinter.print(item)).isEqualTo("{print(1);}"));
    }

    @Test
    void patternsNestOnlyAsDeeplyAsTheNestingLimitAllows() {
        var depth = TokenStream.MAXIMUM_NESTING_DEPTH + 1;
        parse("if let " + "Some(".repeat(depth) + "x" + ")".repeat(depth) + " = y { }\nprint(1);");

        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly("E0105");
    }

    @Test
    void onlyAVariableCanBeAssigned() {
        parse("{ f() = 2; (x) = 3; }");

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly("only a variable can be assigned", "only a variable can be assigned");
    }

    @Test
    void aPathOfNamesCanBeAssigned() {
        var module = parse("{ character.current.gold += 1; flags.found = true; }");

        assertThat(diagnostics).isEmpty();
        assertThat(SyntaxPrinter.print(module.items().getFirst()))
                .isEqualTo("{character.current.gold += 1; flags.found = true;}");
    }

    @Test
    void aMemberOfAnythingButAPathCannotBeAssigned() {
        parse("{ (a).b = 1; a.b().c = 2; f().x += 3; (a.b) = 4; }");

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly(
                        "only a variable can be assigned",
                        "only a variable can be assigned",
                        "only a variable can be assigned",
                        "only a variable can be assigned");
    }

    @Test
    void assignmentIsNotAnExpression() {
        parse("{ a = b = 1; }");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("expected ';', found '='");
    }

    @Test
    void aBlockInAConditionNeedsParentheses() {
        parse("if { true } { }");

        assertThat(diagnostics).extracting(Diagnostic::code).first().isEqualTo("E0101");
    }

    @Test
    void anErrorInsideABlockDoesNotSilenceTheRestOfTheBlock() {
        var module = parse("{\n  print(1 +);\n  print(2 3);\n  print(4);\n}");

        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly("E0101", "E0102");
        var block = ((Statement.BlockStatement) module.items().getFirst()).block();
        assertThat(block.statements()).hasSize(1);
    }

    @Test
    void recoveryStopsAtTheClosingBraceOfTheEnclosingBlock() {
        var module = parse("{ print(1 + }\nprint(2);");

        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly("E0101");
        assertThat(module.items()).hasSize(2);
    }

    @Test
    void recoveryStopsAtAKeywordThatStartsALine() {
        var module = parse("{\n  print(1 + 2 3\n  let x = 1;\n  print(x);\n}");

        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly("E0102");
        var block = ((Statement.BlockStatement) module.items().getFirst()).block();
        assertThat(block.statements()).hasSize(2);
    }

    /// A broken `return` is kept with an erroneous value, so that its path still ends there.
    @Test
    void aBrokenReturnKeepsItsPlaceWithAnErroneousValue() {
        var module = parse("{ return 1 +; print(1); }");

        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly("E0101");
        var block = ((Statement.BlockStatement) module.items().getFirst()).block();
        assertThat(block.statements()).hasSize(2);
        var returnStatement = (Statement.ReturnStatement) block.statements().getFirst();
        assertThat(returnStatement.value()).isInstanceOf(Expression.ErrorExpression.class);
    }

    @Test
    void aBrokenDeclarationKeepsItsNameWithAnErroneousInitialiser() {
        var module = parse("{ let x = 1 +; print(x); }");

        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly("E0101");
        var block = ((Statement.BlockStatement) module.items().getFirst()).block();
        assertThat(block.statements()).hasSize(2);
        var declaration = (Statement.VariableDeclaration) block.statements().getFirst();
        assertThat(declaration.initializer()).isInstanceOf(Expression.ErrorExpression.class);
    }

    @Test
    void aMissingClosingBraceIsReportedAtTheEndOfTheFile() {
        parse("{\n  print(1);\n");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("expected '}', found end of file");
    }

    @Test
    void anExpectedIdentifierIsDescribedInWords() {
        parse("let = 1;");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("expected an identifier, found '='");
    }

    @Test
    void blocksCountTowardTheNestingLimitAndGiveOneDiagnostic() {
        parse("{".repeat(10_000) + "}".repeat(10_000) + "\nprint(1);");

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly("code is nested too deeply; the limit is 256 levels");
    }

    @Test
    void aLongElseIfChainDoesNotCountAsNesting() {
        parse("if a { }" + " else if a { }".repeat(5_000));

        assertThat(diagnostics).isEmpty();
    }

    @Test
    void aStatementStartingWithAnUnexpectedTokenIsSkippedWhole() {
        var module = parse("module 1 + 2;\nprint(3);");

        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly("E0101");
        assertThat(module.items()).hasSize(1);
    }

    @Test
    void aSnippetEndsWithATrailingExpressionWithoutSemicolon() {
        var snippet = parseSnippet("let x = 1;\nx + 1");

        assertThat(diagnostics).isEmpty();
        assertThat(snippet.body().statements()).hasSize(1);
        assertThat(snippet.body().trailingExpression())
                .isNotNull()
                .satisfies(trailing -> assertThat(SyntaxPrinter.print(trailing)).isEqualTo("(x + 1)"));
        assertThat(snippet.body().span()).isEqualTo(new SourceSpan(0, 16));
    }

    @Test
    void aSnippetEndingWithASemicolonOrABlockStatementHasNoTrailingExpressionOrABlockOne() {
        assertThat(parseSnippet("print(1);").body().trailingExpression()).isNull();
        assertThat(parseSnippet("if a { 1 } else { 2 }").body().trailingExpression())
                .isInstanceOf(Expression.IfExpression.class);
        assertThat(diagnostics).isEmpty();
    }

    @Test
    void aSnippetSpanRunsFromItsFirstTokenToItsLastAndIsEmptyWithoutTokens() {
        assertThat(parseSnippet("  // note\n  1; // done\n  ").body().span()).isEqualTo(new SourceSpan(12, 14));
        assertThat(parseSnippet("  // only a comment").body().span()).isEqualTo(SourceSpan.emptyAt(0));
    }

    @Test
    void aSnippetsStatementsRecoverFromErrorsAsABlocksDo() {
        var snippet = parseSnippet("let = 1;\nprint(2)");

        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly("E0102");
        assertThat(snippet.body().trailingExpression()).isNotNull();
    }

    private SnippetSyntax parseSnippet(String text) {
        var source = new SourceText("<snippet>", text);
        var bag = new DiagnosticBag(source);
        var snippet = Parser.parseSnippet(source, Lexer.tokenize(source, bag), bag);
        diagnostics = bag.diagnostics();
        return snippet;
    }

    private Expression parseExpression(String expressionSource) {
        var module = parse(expressionSource + ";");
        assertThat(module.items()).hasSize(1);
        return ((ExpressionStatement) module.items().getFirst()).expression();
    }

    private ModuleSyntax parse(String text) {
        var source = new SourceText("test.script", text);
        var bag = new DiagnosticBag(source);
        var module = Parser.parse(source, Lexer.tokenize(source, bag), bag);
        diagnostics = bag.diagnostics();
        return module;
    }
}
