package be.imgn.script.internal.lowering;

import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.Operands;
import java.util.List;

/// The operands of a lowered operation in the order the emitter evaluates them, and the operation rebuilt around other
/// operands, for the spilling (milestone 4 design 7.5). What an emitter pushes before the operands (the services
/// object of `print`, the random generator, `new C; dup` of a Java or record construction, the array of a long
/// interpolation) is a constant, and so pure: it is not listed, and it is pushed after whatever the spilling places
/// before the operation.
///
/// A lowered switch lists only its selector: its cases have no effect and are evaluated only after the switch has
/// consumed the selector.
final class EmissionOperands {

    private EmissionOperands() {}

    /// Returns the operands of `expression`, an operation of the lowered tree, in emission order; a leaf has none.
    ///
    /// @throws IllegalStateException if `expression` is a block, an `if` or a node that lowering removes
    static List<BoundExpression> of(BoundExpression expression) {
        return switch (expression) {
            case BoundExpression.Operation operation -> ofOperation(operation);
            case BoundExpression.Invocation invocation -> Operands.of(invocation);
            case BoundExpression.JavaFieldRead read -> Operands.of(read);
            case BoundExpression.SwitchValue switchValue -> List.of(switchValue.selector());
            case BoundExpression.RecordConstruction construction -> construction.components();
            case BoundExpression.RuntimeCall call -> call.operands();
            case BoundExpression.HelperCall call -> call.operands();
            case BoundExpression.NewStorage storage -> List.of(storage.length());
            case BoundExpression.ColumnRead read -> List.of(read.storage(), read.index());
            case BoundExpression.EmptyStorage _,
                    BoundExpression.RegisterRead _,
                    BoundExpression.RecordAccessor _,
                    BoundExpression.GlobalScalarRead _,
                    BoundExpression.Literal _,
                    BoundExpression.LocalRead _,
                    BoundExpression.ModuleVariableRead _,
                    BoundExpression.GlobalVariableRead _,
                    BoundExpression.HostArrayRead _,
                    BoundExpression.ErrorExpression _ -> List.of();
            case BoundExpression.ControlValue _, BoundExpression.Compound _, BoundExpression.CollectionExpression _ ->
                throw notAnOperation(expression);
        };
    }

    /// Returns `expression` with `operands`, one for each of [#of(BoundExpression)] and in its order, in their place.
    static BoundExpression with(BoundExpression expression, List<BoundExpression> operands) {
        return switch (expression) {
            case BoundExpression.Operation operation -> withOperands(operation, operands);
            case BoundExpression.Invocation invocation -> withOperands(invocation, operands);
            case BoundExpression.JavaFieldRead read ->
                new BoundExpression.JavaFieldRead(read.field(), operands.getFirst(), read.span());
            case BoundExpression.SwitchValue switchValue ->
                new BoundExpression.SwitchValue(
                        operands.getFirst(), switchValue.cases(), switchValue.type(), switchValue.span());
            case BoundExpression.RecordConstruction construction ->
                new BoundExpression.RecordConstruction(construction.recordClass(), operands, construction.span());
            case BoundExpression.RuntimeCall call ->
                new BoundExpression.RuntimeCall(call.member(), operands, call.onPinStack(), call.type(), call.span());
            case BoundExpression.HelperCall call ->
                new BoundExpression.HelperCall(call.helper(), call.collectionType(), operands, call.span());
            case BoundExpression.NewStorage storage ->
                new BoundExpression.NewStorage(
                        storage.descriptor(), operands.getFirst(), storage.type(), storage.span());
            case BoundExpression.ColumnRead read ->
                new BoundExpression.ColumnRead(
                        operands.getFirst(),
                        read.column(),
                        operands.get(1),
                        read.checksIndex(),
                        read.type(),
                        read.span());
            default -> expression;
        };
    }

    private static List<BoundExpression> ofOperation(BoundExpression.Operation operation) {
        return switch (operation) {
            case BoundExpression.Unary unary -> List.of(unary.operand());
            case BoundExpression.Binary binary -> List.of(binary.left(), binary.right());
            case BoundExpression.Conversion conversion -> List.of(conversion.operand());
            case BoundExpression.JavaWidening widening -> List.of(widening.operand());
            case BoundExpression.Interpolation _ -> throw notAnOperation(operation);
        };
    }

    private static BoundExpression withOperands(BoundExpression.Operation operation, List<BoundExpression> operands) {
        return switch (operation) {
            case BoundExpression.Unary unary ->
                new BoundExpression.Unary(
                        unary.operator(), operands.getFirst(), unary.type(), unary.operatorSpan(), unary.span());
            case BoundExpression.Binary binary ->
                new BoundExpression.Binary(
                        binary.operator(),
                        operands.getFirst(),
                        operands.get(1),
                        binary.type(),
                        binary.operatorSpan(),
                        binary.span());
            case BoundExpression.Conversion conversion ->
                new BoundExpression.Conversion(conversion.target(), operands.getFirst(), conversion.span());
            case BoundExpression.JavaWidening widening ->
                new BoundExpression.JavaWidening(operands.getFirst(), widening.type(), widening.span());
            case BoundExpression.Interpolation _ -> throw notAnOperation(operation);
        };
    }

    private static BoundExpression withOperands(BoundExpression.Invocation invocation, List<BoundExpression> operands) {
        return switch (invocation) {
            case BoundExpression.Print print -> new BoundExpression.Print(operands.getFirst(), print.span());
            case BoundExpression.Call call -> new BoundExpression.Call(call.function(), operands, call.span());
            case BoundExpression.ValueCall call ->
                new BoundExpression.ValueCall(operands.getFirst(), operands.subList(1, operands.size()), call.span());
            case BoundExpression.BuiltinCall call ->
                new BoundExpression.BuiltinCall(call.function(), operands, call.span());
            case BoundExpression.HostFunctionCall call ->
                new BoundExpression.HostFunctionCall(call.path(), call.signature(), operands, call.span());
            case BoundExpression.JavaNew construction ->
                new BoundExpression.JavaNew(
                        construction.constructor(), operands, construction.mapping(), construction.span());
            case BoundExpression.JavaCall call -> withOperands(call, operands);
            case BoundExpression.OperatorCall _, BoundExpression.UnaryOperatorCall _ ->
                throw notAnOperation(invocation);
        };
    }

    /// Returns `call` with `operands`: its receiver first, if it has one, then its arguments.
    private static BoundExpression withOperands(BoundExpression.JavaCall call, List<BoundExpression> operands) {
        if (call.receiver() == null) {
            return new BoundExpression.JavaCall(
                    call.method(), null, operands, call.mapping(), call.nameSpan(), call.span());
        }
        return new BoundExpression.JavaCall(
                call.method(),
                operands.getFirst(),
                operands.subList(1, operands.size()),
                call.mapping(),
                call.nameSpan(),
                call.span());
    }

    private static IllegalStateException notAnOperation(BoundExpression expression) {
        return new IllegalStateException("not an operation of the lowered tree: " + expression);
    }
}
