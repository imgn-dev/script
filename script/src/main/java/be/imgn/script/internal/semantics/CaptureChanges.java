package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/// Warns about a `var` local that a lambda captures and that code changes after the lambda is created (milestone 6
/// design 1.3, W0008): the lambda keeps the value the local had, which can surprise.
///
/// A change is M5 R3's: an assignment, a compound assignment, a changing method, an element or field write rooted
/// at the local, or a `for var` over it. It can run after the lambda is created when it comes after the lambda in
/// the source, which is then in the local's scope, or when a loop encloses both the lambda and the change and lies
/// in the local's scope, the local being declared before the loop. Each body is checked on its own: the captured
/// names are immutable in the lambda's body (E0216), so only the body creating the lambda changes them. An inlined
/// lambda (design 4.2) is not checked: it ends with the member it is passed to, before any later change.
final class CaptureChanges {

    private final BindingContext context;

    /// The loops enclosing the code being walked, innermost first.
    private final ArrayDeque<Loop> loops = new ArrayDeque<>();

    /// The number of loops met so far in the body being walked, which numbers the next one.
    private int loopCount;

    /// The captures of `var` locals made in the body being walked, in source order.
    private final List<Capture> captures = new ArrayList<>();

    /// The changes of locals made in the body being walked, in source order.
    private final List<Change> changes = new ArrayList<>();

    private CaptureChanges(BindingContext context) {
        this.context = context;
    }

    /// Reports W0008 for each lambda of `bodies`, each the code of one function, lambda or the top-level code,
    /// that captures a `var` local changed afterwards, once per lambda and local, at the capture's first mention.
    static void check(List<List<BoundStatement>> bodies, BindingContext context) {
        for (var body : bodies) {
            var changes = new CaptureChanges(context);
            changes.walk(body);
            changes.report();
        }
    }

    private void walk(List<BoundStatement> body) {
        var walker = new BoundTreeWalker(this::visit, this::visit, new BoundTreeWalker.Scopes() {
            @Override
            public void exitStatement(BoundStatement statement) {
                if (statement instanceof BoundStatement.Looping) {
                    loops.pop();
                }
            }
        });
        for (var statement : body) {
            walker.walk(statement);
        }
    }

    private void visit(BoundStatement statement) {
        if (statement instanceof BoundStatement.Looping) {
            loops.push(new Loop(loopCount++, statement.span().start()));
        }
        var changed = LoopConflicts.changedLocal(statement);
        if (changed != null && changed.kind() == LocalKind.VAR) {
            changes.add(new Change(changed, statement.span(), List.copyOf(loops)));
        }
    }

    private void visit(BoundExpression expression) {
        var changed = LoopConflicts.changedLocal(expression);
        if (changed != null && changed.kind() == LocalKind.VAR) {
            changes.add(new Change(changed, expression.span(), List.copyOf(loops)));
        }
        if (expression instanceof BoundExpression.Lambda lambda
                && lambda.lambda().form() != LambdaForm.INLINED) {
            for (var capture : lambda.lambda().captures()) {
                if (capture.source().kind() == LocalKind.VAR) {
                    captures.add(new Capture(capture, lambda.span(), List.copyOf(loops)));
                }
            }
        }
    }

    private void report() {
        for (var capture : captures) {
            for (var change : changes) {
                if (change.local() == capture.capture().source() && runsAfter(capture, change)) {
                    context.report(
                            DiagnosticCode.CAPTURED_THEN_CHANGED,
                            capture.capture().firstMention(),
                            change.local().name());
                    break;
                }
            }
        }
    }

    /// Returns whether `change` can run after the lambda of `capture` is created: it follows the lambda, or a
    /// loop declared after the local encloses both.
    private static boolean runsAfter(Capture capture, Change change) {
        if (change.span().start() >= capture.lambdaSpan().end()) {
            return true;
        }
        var declared = change.local().declarationSpan().start();
        for (var loop : capture.loops()) {
            if (declared < loop.start() && change.loops().contains(loop)) {
                return true;
            }
        }
        return false;
    }

    /// The loop numbered `number` in its body, which starts at `start`.
    private record Loop(int number, int start) {}

    /// A capture of a `var` local by the lambda at `lambdaSpan`, inside `loops`, innermost first.
    private record Capture(LambdaSymbol.Capture capture, SourceSpan lambdaSpan, List<Loop> loops) {}

    /// A change of `local` at `span`, inside `loops`, innermost first.
    private record Change(LocalVariable local, SourceSpan span, List<Loop> loops) {}
}
