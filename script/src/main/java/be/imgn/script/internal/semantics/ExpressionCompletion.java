package be.imgn.script.internal.semantics;

import java.util.List;
import org.jspecify.annotations.Nullable;

/// Whether an expression can complete normally (design 4). An expression cannot when it always evaluates a block or an
/// `if` value that cannot; a statement built on it cannot complete either, so the code after it is unreachable, and
/// lowering leaves no code behind it for the emitter (design 9.3).
public final class ExpressionCompletion {

    private ExpressionCompletion() {}

    /// Returns whether `expression` can complete normally. The right operand of `&&` and `||` does not count, since it
    /// may not be evaluated.
    public static boolean completesNormally(BoundExpression expression) {
        return switch (expression) {
            case BoundExpression.Literal _,
                    BoundExpression.LocalRead _,
                    BoundExpression.ModuleVariableRead _,
                    BoundExpression.GlobalVariableRead _,
                    BoundExpression.HostArrayRead _,
                    BoundExpression.ErrorExpression _ -> true;
            case BoundExpression.Lowered lowered -> allCompleteNormally(Operands.of(lowered));
            case BoundExpression.Operation operation -> operationCompletesNormally(operation);
            case BoundExpression.Invocation invocation -> allCompleteNormally(Operands.of(invocation));
            case BoundExpression.JavaFieldRead read -> allCompleteNormally(Operands.of(read));
            case BoundExpression.BlockValue block -> block.block().completesNormally();
            case BoundExpression.IfValue ifValue -> ifCompletesNormally(ifValue.arms(), ifValue.elseBlock());
            case BoundExpression.MatchValue match -> matchCompletesNormally(match.scrutinee(), match.arms());
            case BoundExpression.Compound compound -> allCompleteNormally(Operands.of(compound));
            case BoundExpression.CollectionExpression collection -> allCompleteNormally(Operands.of(collection));
            // Creating a lambda reads its captures; its body runs only when it is called.
            case BoundExpression.Lambda lambda -> allCompleteNormally(lambda.captures());
        };
    }

    private static boolean operationCompletesNormally(BoundExpression.Operation operation) {
        return switch (operation) {
            case BoundExpression.Unary unary -> completesNormally(unary.operand());
            case BoundExpression.Binary binary ->
                completesNormally(binary.left()) && (isShortCircuit(binary) || completesNormally(binary.right()));
            case BoundExpression.Conversion conversion -> completesNormally(conversion.operand());
            case BoundExpression.JavaWidening widening -> completesNormally(widening.operand());
            case BoundExpression.JavaCallback callback -> completesNormally(callback.function());
            case BoundExpression.Interpolation interpolation -> allCompleteNormally(interpolation.parts());
        };
    }

    /// Returns whether an `if` can complete normally: through the first arm whose condition holds and whose block
    /// completes, or, once every condition is evaluated, through its `else` block or past it when it has none. A
    /// condition, `if let` included, completes when its head does.
    public static boolean ifCompletesNormally(List<BoundIfArm> arms, @Nullable BoundBlock elseBlock) {
        for (var arm : arms) {
            if (!completesNormally(arm.condition().head())) {
                return false;
            }
            if (arm.block().completesNormally()) {
                return true;
            }
        }
        return elseBlock == null || elseBlock.completesNormally();
    }

    /// Returns whether a `match` can complete normally: once its scrutinee completes, through an arm whose guard, if
    /// any, completes and whose body completes. A `match` covers every value (milestone 4 design 4.4), so it has no
    /// other way past it.
    public static boolean matchCompletesNormally(BoundExpression scrutinee, List<BoundArm> arms) {
        if (!completesNormally(scrutinee)) {
            return false;
        }
        for (var arm : arms) {
            var guard = arm.guard();
            if ((guard == null || completesNormally(guard)) && arm.body().completesNormally()) {
                return true;
            }
        }
        return false;
    }
    /// Returns whether `binary` is `&&` or `||`, whose right operand is evaluated only when the left does not decide.
    public static boolean isShortCircuit(BoundExpression.Binary binary) {
        return binary.operator() == BoundBinaryOperator.BOOL_AND || binary.operator() == BoundBinaryOperator.BOOL_OR;
    }

    /// Returns whether every expression of `expressions`, evaluated in order, can complete normally. A plain loop
    /// rather than a stream, as in every recursive stage (design 8.4).
    public static boolean allCompleteNormally(List<BoundExpression> expressions) {
        for (var expression : expressions) {
            if (!completesNormally(expression)) {
                return false;
            }
        }
        return true;
    }
}
