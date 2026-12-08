package be.imgn.script.internal.diagnostics;

import be.imgn.script.Diagnostic;
import be.imgn.script.Diagnostic.Severity;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.SourceText;
import java.util.ArrayList;
import java.util.List;

/// Collects the diagnostics of one compilation of one source, in the order they are reported.
///
/// Compiler stages report problems here instead of throwing, so that one run reports as many problems as possible.
public final class DiagnosticBag {

    private final SourceText sourceText;
    private final List<Diagnostic> diagnostics = new ArrayList<>();

    public DiagnosticBag(SourceText sourceText) {
        this.sourceText = sourceText;
    }

    public void report(DiagnosticCode code, SourceSpan span, Object... messageArguments) {
        var location = sourceText.locationOf(span);
        diagnostics.add(new Diagnostic(code.severity(), code.code(), code.message(messageArguments), location));
    }

    public boolean hasErrors() {
        return diagnostics.stream().anyMatch(diagnostic -> diagnostic.severity() == Severity.ERROR);
    }

    public List<Diagnostic> diagnostics() {
        return List.copyOf(diagnostics);
    }
}
