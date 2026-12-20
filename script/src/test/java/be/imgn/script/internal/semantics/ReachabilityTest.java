package be.imgn.script.internal.semantics;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Diagnostic;
import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.syntax.Lexer;
import be.imgn.script.internal.syntax.Parser;
import be.imgn.script.internal.syntax.SourceText;
import be.imgn.script.internal.vm.GlobalScope;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/// Whether statements complete normally (design 4), the unreachable-code warning, and the rules for `break` and
/// `continue` (design 5.4).
class ReachabilityTest {

    private List<Diagnostic> diagnostics = List.of();

    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {
                "while true { } ~ false",
                "while true { break; } ~ true",
                "while true { if 1 < 2 { break; } } ~ true",
                "while true { while true { break; } } ~ false",
                "while false { } ~ true",
                "while 1 > 2 { } ~ true",
                "while 1 < 2 { } ~ false",
                "while 1 / 0 == 0 { } ~ true",
                "for i in 0..10 { break; } ~ true",
                "for i in 0..10 { while true { } } ~ true",
                "{ while true { } } ~ false",
                "if 1 < 2 { while true { } } ~ true",
                "if 1 < 2 { while true { } } else { while true { } } ~ false",
                "if 1 < 2 { while true { } } else { } ~ true"
            })
    void aStatementCompletesNormallyByTheRulesOfDesign4(String source, boolean completesNormally) {
        var statement = check(source).statements().getFirst();

        assertThat(diagnostics).isEmpty();
        assertThat(statement.completesNormally()).isEqualTo(completesNormally);
    }

    @Test
    void theFirstUnreachableStatementOfABlockIsReportedOnce() {
        check("{\n  while true { }\n  print(1);\n  print(2);\n}");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("unreachable code");
        assertThat(requireNonNull(diagnostics.getFirst().location()).line()).isEqualTo(3);
        assertThat(diagnostics.getFirst().severity()).isEqualTo(Diagnostic.Severity.WARNING);
    }

    @Test
    void codeInsideUnreachableCodeIsNotReportedAgain() {
        check("while true { }\n{\n  print(1);\n  while true { }\n  print(2);\n}");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("unreachable code");
        assertThat(requireNonNull(diagnostics.getFirst().location()).line()).isEqualTo(2);
    }

    @Test
    void unreachableStatementsAreStillChecked() {
        check("{\n  while true { }\n  print(missing);\n}");

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly("unreachable code", "unknown name 'missing'");
    }

    @Test
    void anUnreachableTrailingExpressionIsReported() {
        check("{ let v = { while true { } 1 }; }");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("unreachable code");
    }

    @Test
    void anUnreachableBreakDoesNotEndItsLoop() {
        var module = check("while true { while true { } break; }");

        assertThat(module.statements().getFirst().completesNormally()).isFalse();
        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("unreachable code");
    }

    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            quoteCharacter = '|',
            value = {
                "break; ~ 'break' can only be used inside a loop",
                "{ continue; } ~ 'continue' can only be used inside a loop",
                "while true { let v = { break; 1 }; } ~ 'break' cannot leave a block that is used as a value",
                "while true { print(if true { continue; 1 } else { 2 }); }"
                        + " ~ 'continue' cannot leave a block that is used as a value"
            })
    void aJumpNeedsALoopItCanReach(String source, String message) {
        check(source);

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly(message);
    }

    @Test
    void aJumpMayLeaveALoopInsideAValueBlock() {
        check("print({ var n = 0; while true { n += 1; if n > 3 { break; } } n });");

        assertThat(diagnostics).isEmpty();
    }

    private BoundModule check(String text) {
        var source = new SourceText("test.script", text);
        var bag = new DiagnosticBag(source);
        var syntax = Parser.parse(source, Lexer.tokenize(source, bag), bag);
        var module = Checker.check(syntax, "test", GlobalScope.EMPTY, bag);
        diagnostics = bag.diagnostics();
        return module;
    }
}
