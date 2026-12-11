package be.imgn.script.internal.semantics;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/// Walks code together with the bodies of the lambdas written in it, at any depth, for the checks that treat a
/// lambda's body as part of the code that creates it: the module variables a function uses (milestone 6 design
/// 1.4). [BoundTreeWalker] itself never enters a lambda's body, which is a function body of its own.
final class LambdaBodies {

    private LambdaBodies() {}

    /// Walks `root`, then the body of each lambda found in it or in a body already walked, once each, with
    /// `onStatement` and `onExpression`.
    static void walk(
            BoundStatement root, Consumer<BoundStatement> onStatement, Consumer<BoundExpression> onExpression) {
        var pending = new ArrayDeque<BoundBlock>();
        var seen = Collections.newSetFromMap(new IdentityHashMap<LambdaSymbol, Boolean>());
        var walker = new BoundTreeWalker(onStatement, expression -> {
            onExpression.accept(expression);
            var lambda = lambdaOf(expression);
            if (lambda != null && seen.add(lambda)) {
                pending.add(lambda.body());
            }
        });
        walker.walk(root);
        while (!pending.isEmpty()) {
            walker.walk(new BoundStatement.BlockStatement(pending.poll()));
        }
    }

    /// Returns the lambda `expression` creates: a lambda that captures, or one that does not, which is a
    /// constant; `null` for any other expression, and for a lambda of another module, which an imported constant
    /// holds: its body is that module's.
    static @Nullable LambdaSymbol lambdaOf(BoundExpression expression) {
        return switch (expression) {
            case BoundExpression.Lambda lambda -> lambda.lambda();
            case BoundExpression.FunctionConstant(LambdaSymbol lambda, var _, var _)
            when !CompilingModule.isForeign(lambda) -> lambda;
            default -> null;
        };
    }
}
