package be.imgn.script.internal.compiler;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Diagnostic;
import be.imgn.script.Diagnostic.Severity;
import be.imgn.script.SourceLocation;
import java.util.List;
import org.junit.jupiter.api.Test;

class DiagnosticOrderTest {

    @Test
    void diagnosticsAreSortedByStartAndKeepTheirReportOrderAtTheSameStart() {
        var reported =
                List.of(diagnostic("E0102", 9), diagnostic("W0002", 3), diagnostic("E0202", 3), diagnostic("W0001", 0));

        assertThat(DiagnosticOrder.sorted(reported))
                .extracting(Diagnostic::code)
                .containsExactly("W0001", "W0002", "E0202", "E0102");
    }

    private static Diagnostic diagnostic(String code, int startOffset) {
        var severity = code.startsWith("W") ? Severity.WARNING : Severity.ERROR;
        var location = new SourceLocation("a.script", 1, startOffset + 1, startOffset, startOffset + 1);
        return new Diagnostic(severity, code, "message", location, "line");
    }
}
