package be.imgn.script.internal.diagnostics;

import be.imgn.script.Diagnostic;
import be.imgn.script.Diagnostic.Severity;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.SourceText;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Collects the diagnostics of one compilation of one source, in the order they are reported.
///
/// Compiler stages report problems here instead of throwing, so that one run reports as many problems as possible.
/// At most [#MAXIMUM_ERRORS] errors and [#MAXIMUM_WARNINGS] warnings are kept: the next one of each severity is
/// replaced by a final diagnostic of that severity saying that reporting stopped, and later ones are dropped, so that a
/// hostile script cannot make diagnostics exhaust memory.
///
/// A report only records its code, span and arguments; messages are formatted when [#diagnostics()] is called. The
/// parser and checker report from deep recursion, and formatting there could be the first use of JDK classes that a
/// stack overflow during their initialisation would leave unusable for the rest of the process.
public final class DiagnosticBag {

    public static final int MAXIMUM_ERRORS = 100;

    public static final int MAXIMUM_WARNINGS = 100;

    private final SourceText sourceText;
    private final List<Report> reports = new ArrayList<>();
    private int errorCount;
    private int warningCount;

    /// The bag every later report goes to, once [#forwardTo(DiagnosticBag)] set it; `null` until then.
    private @Nullable DiagnosticBag forwarded;

    public DiagnosticBag(SourceText sourceText) {
        this.sourceText = sourceText;
    }

    /// Makes every later report, and every later question about the source and its errors, go to `target`, the bag
    /// of another source; the diagnostics this bag collected so far stay its own. A snippet in a module's scope is
    /// bound by the binders that checked the module, which hold the module's bag: from then on, what they report is
    /// the snippet's (milestone 9 design 5.2), and the module's own warnings stay out of the snippet's diagnostics.
    public void forwardTo(DiagnosticBag target) {
        forwarded = target;
    }

    /// Returns the text of the source that `span` covers, as diagnostics quote it.
    public String textOf(SourceSpan span) {
        var target = forwarded;
        if (target != null) {
            return target.textOf(span);
        }
        return sourceText.text().substring(span.start(), span.end());
    }

    public void report(DiagnosticCode code, SourceSpan span, Object... messageArguments) {
        var target = forwarded;
        if (target != null) {
            target.report(code, span, messageArguments);
            return;
        }
        int count;
        int maximum;
        DiagnosticCode tooMany;
        if (code.severity() == Severity.ERROR) {
            count = ++errorCount;
            maximum = MAXIMUM_ERRORS;
            tooMany = DiagnosticCode.TOO_MANY_ERRORS;
        } else {
            count = ++warningCount;
            maximum = MAXIMUM_WARNINGS;
            tooMany = DiagnosticCode.TOO_MANY_WARNINGS;
        }
        if (count <= maximum) {
            reports.add(new Report(code, span, List.of(messageArguments)));
        } else if (count == maximum + 1) {
            reports.add(new Report(tooMany, span, List.<Object>of(maximum)));
        }
    }

    /// Reports as [#report] does, unless the same diagnostic was reported at the same place already: a warning that
    /// several enclosing constructs find, such as W0007 for nested loops over the same collection.
    public void reportOnce(DiagnosticCode code, SourceSpan span, Object... messageArguments) {
        var target = forwarded;
        if (target != null) {
            target.reportOnce(code, span, messageArguments);
        } else if (!reports.contains(new Report(code, span, List.of(messageArguments)))) {
            report(code, span, messageArguments);
        }
    }

    /// Returns whether a diagnostic of `code` was reported at `span` already.
    public boolean reportedAt(DiagnosticCode code, SourceSpan span) {
        var target = forwarded;
        if (target != null) {
            return target.reportedAt(code, span);
        }
        return reports.stream()
                .anyMatch(report -> report.code() == code && report.span().equals(span));
    }

    public boolean hasErrors() {
        var target = forwarded;
        if (target != null) {
            return target.hasErrors();
        }
        return errorCount > 0;
    }

    /// Returns the diagnostics this bag collected itself, formatted, in report order: none that it forwarded.
    public List<Diagnostic> diagnostics() {
        return reports.stream().map(this::toDiagnostic).toList();
    }

    private Diagnostic toDiagnostic(Report report) {
        var location = sourceText.locationOf(report.span());
        var code = report.code();
        return new Diagnostic(
                code.severity(),
                code.code(),
                code.message(report.messageArguments().toArray()),
                location,
                sourceText.lineText(location.line()));
    }

    private record Report(DiagnosticCode code, SourceSpan span, List<Object> messageArguments) {}
}
