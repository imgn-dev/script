package be.imgn.script.internal.lowering;

import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.semantics.BoundBinaryOperator;
import be.imgn.script.internal.semantics.BoundBlock;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundIfArm;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BuiltinFunction;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.BuiltinVariants;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayList;
import java.util.List;

/// Lowers the calls of built-ins whose value is an `Option` (milestone 4 design 3.6), after their operands,
/// gathered left to right:
///
/// - `i32.parse(s)` and `f32.parse(s)` call a support method that returns the value as a script function does, the
///   tag as its result and the value in a register (design 7.4), which are read right after the call;
/// - `s.indexOf(t)` calls `String.indexOf`, whose index is stored in a hidden local `i`; the tag is
///   `if i < 0 { 1 } else { 0 }` and the value `if i < 0 { 0 } else { i }`, so that `None` holds zero, as every
///   variant's unused slot does (design 7.1).
final class OptionCallLowering {

    /// The name of the hidden variable that holds the index `indexOf` found; hidden variables are never shown, so it
    /// is only for reading lowered trees.
    private static final String INDEX_NAME = "index";

    private final ScalarExpansion expansion;
    private final Layouts layouts;

    OptionCallLowering(ScalarExpansion expansion, Layouts layouts) {
        this.expansion = expansion;
        this.layouts = layouts;
    }

    /// Returns `call`, a call of a built-in whose value is an `Option`, taken apart.
    Expansion expand(BoundExpression.BuiltinCall call) {
        var operands = new ScalarOperands();
        for (var argument : call.arguments()) {
            expansion.addOperand(operands, argument, argument.type());
        }
        var gathered = operands.toExpansion();
        if (!gathered.completes()) {
            return gathered;
        }
        var function = call.function();
        var layout = layouts.layoutOf(call.type());
        // The call itself gives the first scalar, the tag, or the index from which `indexOf` computes it.
        var scalarFunction = new BuiltinFunction(
                function.name(),
                function.receiverType(),
                function.parameterTypes(),
                layout.scalars().getFirst().type(),
                function.property(),
                function.compilation());
        var scalarCall = new BoundExpression.BuiltinCall(scalarFunction, gathered.scalars(), call.span());
        return switch (function.compilation()) {
            case BuiltinFunction.CompoundHelper _ ->
                RegisterTransfers.callResult(gathered.prelude(), scalarCall, layout);
            case BuiltinFunction.Helper _ -> searchResult(gathered.prelude(), scalarCall);
            default -> throw new IllegalStateException("not lowered: " + call);
        };
    }

    /// Returns the `Option<i32>` of `call`, a call of `String.indexOf` after `prelude`, which evaluates its operands.
    private static Expansion searchResult(List<BoundStatement> prelude, BoundExpression.BuiltinCall call) {
        var span = call.span();
        var statements = new ArrayList<>(prelude);
        var index = new LocalVariable(INDEX_NAME, BuiltinType.I32, LocalKind.HIDDEN, span);
        statements.add(new BoundStatement.VariableDeclaration(index, call, span));
        var read = new BoundExpression.LocalRead(index, span);
        var zero = new BoundExpression.IntegerLiteral(0, span);
        var notFound =
                new BoundExpression.Binary(BoundBinaryOperator.I32_LESS, read, zero, BuiltinType.BOOL, span, span);
        var tag = ifValue(
                notFound,
                new BoundExpression.IntegerLiteral(BuiltinVariants.NONE_TAG, span),
                new BoundExpression.IntegerLiteral(BuiltinVariants.SOME_TAG, span),
                span);
        var value = ifValue(notFound, zero, read, span);
        return new Expansion(statements, List.of(tag, value), true);
    }

    /// Returns `if condition { then } else { otherwise }`, an `i32`.
    private static BoundExpression ifValue(
            BoundExpression condition, BoundExpression then, BoundExpression otherwise, SourceSpan span) {
        var arm = new BoundIfArm(condition, new BoundBlock(List.of(), then, true, span));
        return new BoundExpression.IfValue(
                List.of(arm), new BoundBlock(List.of(), otherwise, true, span), BuiltinType.I32, span);
    }
}
