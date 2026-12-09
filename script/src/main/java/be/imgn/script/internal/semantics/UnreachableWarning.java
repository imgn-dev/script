package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.syntax.SourceSpan;

/// Reports unreachable code in one block or module once, on its first unreachable statement (design 4). Code inside
/// unreachable code is not reported again: its enclosing statement already was.
final class UnreachableWarning {

    private final BindingContext context;
    private boolean reported;

    UnreachableWarning(BindingContext context) {
        this.context = context;
    }

    /// Reports `span` if `unreachable` and nothing in this block was reported yet.
    void check(boolean unreachable, SourceSpan span) {
        if (unreachable && !reported) {
            context.report(DiagnosticCode.UNREACHABLE_CODE, span);
            reported = true;
        }
    }
}
