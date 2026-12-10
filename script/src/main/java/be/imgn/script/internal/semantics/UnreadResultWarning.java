package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/// Reports each `let` or `var` local of a `Result` type that no expression reads (W0006, milestone 4 design 3.3):
/// its error is dropped as surely as a discarded call's. Assigning the local is not reading it; a read in unreachable
/// code is, since the bound tree keeps that code. Run after binding, over the whole bound tree of a module or
/// snippet.
final class UnreadResultWarning {

    private UnreadResultWarning() {}

    /// Reports, in declaration order, every local of a `Result` type declared in `roots` that none of them reads.
    static void check(List<BoundStatement> roots, BindingContext context) {
        var declared = new ArrayList<LocalVariable>();
        Set<LocalVariable> read = Collections.newSetFromMap(new IdentityHashMap<>());
        var walker = new BoundTreeWalker(
                statement -> {
                    if (statement instanceof BoundStatement.VariableDeclaration declaration
                            && declaration.variable().type() instanceof ResultType) {
                        declared.add(declaration.variable());
                    }
                },
                expression -> {
                    if (expression instanceof BoundExpression.LocalRead localRead) {
                        read.add(localRead.variable());
                    }
                });
        for (var root : roots) {
            walker.walk(root);
        }
        for (var variable : declared) {
            if (!read.contains(variable)) {
                context.report(DiagnosticCode.UNREAD_RESULT, variable.declarationSpan(), variable.name());
            }
        }
    }
}
