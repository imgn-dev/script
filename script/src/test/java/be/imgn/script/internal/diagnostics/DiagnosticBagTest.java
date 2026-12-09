package be.imgn.script.internal.diagnostics;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Diagnostic;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.SourceText;
import org.junit.jupiter.api.Test;

class DiagnosticBagTest {

    private final SourceText source = new SourceText("test.script", "print(x);\n".repeat(200));
    private final DiagnosticBag bag = new DiagnosticBag(source);

    @Test
    void theHundredAndFirstErrorIsReplacedByAFinalErrorAndLaterOnesAreDropped() {
        for (var line = 0; line < 150; line++) {
            bag.report(DiagnosticCode.UNKNOWN_NAME, nameOnLine(line), "x");
        }

        var diagnostics = bag.diagnostics();

        assertThat(diagnostics).hasSize(101);
        assertThat(diagnostics.subList(0, 100))
                .allMatch(diagnostic -> diagnostic.code().equals("E0201"));
        var last = diagnostics.get(100);
        assertThat(last.code()).isEqualTo("E0236");
        assertThat(last.message()).isEqualTo("too many errors; stopping after 100");
        assertThat(last.location().line()).isEqualTo(101);
        assertThat(last.location().column()).isEqualTo(7);
        assertThat(bag.hasErrors()).isTrue();
    }

    @Test
    void diagnosticsOnOneLineShareTheLineText() {
        bag.report(DiagnosticCode.UNKNOWN_NAME, nameOnLine(3), "x");
        bag.report(DiagnosticCode.UNUSED_EXPRESSION, nameOnLine(3));

        var diagnostics = bag.diagnostics();

        assertThat(diagnostics.get(0).sourceLine())
                .isEqualTo("print(x);")
                .isSameAs(diagnostics.get(1).sourceLine());
    }

    @Test
    void messagesAreFormattedWhenTheDiagnosticsAreRead() {
        bag.report(DiagnosticCode.UNKNOWN_NAME, nameOnLine(0), "speed");

        assertThat(bag.diagnostics()).extracting(Diagnostic::message).containsExactly("unknown name 'speed'");
    }

    private static SourceSpan nameOnLine(int line) {
        var start = line * "print(x);\n".length() + "print(".length();
        return new SourceSpan(start, start + 1);
    }
}
