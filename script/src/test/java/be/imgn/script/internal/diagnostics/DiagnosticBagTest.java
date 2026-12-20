package be.imgn.script.internal.diagnostics;

import static java.util.Objects.requireNonNull;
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
        assertThat(requireNonNull(last.location()).line()).isEqualTo(101);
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

    /// Once forwarded, a bag's reports, its source's text and its errors are the target's; what it collected before
    /// stays its own.
    @Test
    void aForwardedBagReportsToItsTarget() {
        var snippet = new DiagnosticBag(new SourceText("snippet", "speed + 1"));
        bag.report(DiagnosticCode.UNREACHABLE_CODE, nameOnLine(0));

        bag.forwardTo(snippet);
        bag.report(DiagnosticCode.UNKNOWN_NAME, new SourceSpan(0, 5), "speed");
        bag.reportOnce(DiagnosticCode.UNKNOWN_NAME, new SourceSpan(0, 5), "speed");

        assertThat(bag.textOf(new SourceSpan(0, 5))).isEqualTo("speed");
        assertThat(bag.hasErrors()).isTrue();
        assertThat(bag.diagnostics()).extracting(Diagnostic::code).containsExactly("W0002");
        assertThat(snippet.diagnostics()).extracting(Diagnostic::code).containsExactly("E0201");
    }

    private static SourceSpan nameOnLine(int line) {
        var start = line * "print(x);\n".length() + "print(".length();
        return new SourceSpan(start, start + 1);
    }
}
