package be.imgn.script.internal.syntax;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Diagnostic;
import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.syntax.Expression.BinaryExpression;
import be.imgn.script.internal.syntax.Statement.ExpressionStatement;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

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
                "new A(new B(a + 1)) ~ new A(new B((a + 1)))"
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
                "-0x80000000 ~ -2147483648",
                "-0xFFFFFFFF ~ 1",
                "-5 ~ -5"
            })
    void aMinusDirectlyBeforeAnIntegerLiteralFormsANegativeLiteral(String source, String expectedTree) {
        assertThat(SyntaxPrinter.print(parseExpression(source))).isEqualTo(expectedTree);
        assertThat(diagnostics).isEmpty();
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
        assertThat(diagnostics.getFirst().location().column()).isEqualTo(13);
    }

    @Test
    void aMissingExpressionIsReportedAtTheTokenFound() {
        parse("print(1 + );");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("expected an expression, found ')'");
        assertThat(diagnostics.getFirst().location().column()).isEqualTo(11);
    }

    @Test
    void aMissingTokenIsReportedAtTheEndOfThePreviousToken() {
        parse("print(1\n;");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("expected ')', found ';'");
        assertThat(diagnostics.getFirst().location().line()).isEqualTo(1);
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
        parse("print(1?);\nmatch x;\nprint(_);");

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly(
                        "expected ')', found '?'",
                        "expected an expression, found 'match'",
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
                "let v = if let x = m { x } else { 0 }; ~ let v = if let x = m {x} else {0};"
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

    @Test
    void onlyFunctionsCanBeExported() {
        var module = parse("export let x = 1;\nprint(2);");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("only functions can be exported");
        assertThat(module.items()).hasSize(2);
        // The variable stays declared, so that its uses report nothing more.
        assertThat(((Statement.VariableDeclaration) module.items().getFirst()).name())
                .isEqualTo("x");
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
    void aForLoopVariableIsAName() {
        parse("for var i in 0..2 { }");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("expected an identifier, found 'var'");
    }

    @Test
    void anElseIfChainIsOneNode() {
        var module = parse("if a { } else if b { } else if c { } else { }");

        var ifExpression = ((Statement.IfStatement) module.items().getFirst()).ifExpression();
        assertThat(ifExpression.arms()).hasSize(3);
        assertThat(ifExpression.elseBlock()).isNotNull();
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
                "if let 1 = x { } ~ 8",
                "if let a.b = x { } ~ 8",
                "if let Some(y) = x { } ~ 8",
                "if let Ok(y) | Err(y) = x { } ~ 8",
                "if let Point { y, .. } = x { } ~ 8",
                "if let 1 { } ~ 8"
            })
    void anUnsupportedPatternIsReportedOnceAndItsStatementDropped(String source, int column) {
        var module = parse(source + "\nprint(1);");

        assertThat(diagnostics).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo("E0246");
            assertThat(diagnostic.location().column()).isEqualTo(column);
        });
        assertThat(module.items())
                .singleElement()
                .satisfies(item -> assertThat(SyntaxPrinter.print(item)).isEqualTo("print(1);"));
    }

    @Test
    void aPatternWithoutEqualSignIsAMissingEqualSign() {
        parse("if let x { y = 1; }");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("expected '=', found '{'");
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
        var module = parse("match 1 + 2;\nprint(3);");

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
