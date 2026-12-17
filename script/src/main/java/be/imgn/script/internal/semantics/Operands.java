package be.imgn.script.internal.semantics;

import java.util.ArrayList;
import java.util.List;

/// The operands of invocations, of Java field reads and of Java field stores, in evaluation order: the receiver of a
/// Java member, if any, then the arguments or the value stored (milestone 3 design 4.1); and those of compound
/// expressions (milestone 4 design 1) and of the statements lowering creates (milestone 4 design 7.4, 7.5).
public final class Operands {

    private Operands() {}

    /// Returns the operands of `invocation`: the receiver of a Java method call, if it has one, or the callee
    /// of a call through a function value (milestone 6 design F6), then the arguments; the operands of an
    /// operator definition's call in source order, whichever order the call takes them in.
    public static List<BoundExpression> of(BoundExpression.Invocation invocation) {
        return switch (invocation) {
            case BoundExpression.Print print -> List.of(print.argument());
            case BoundExpression.Call call -> call.arguments();
            case BoundExpression.ValueCall call -> valueCallOperands(call);
            case BoundExpression.BuiltinCall call -> call.arguments();
            case BoundExpression.HostFunctionCall call -> call.arguments();
            case BoundExpression.MemberCall call -> List.of(call.operand());
            case BoundExpression.CoroutineInvocation coroutine -> operandsOf(coroutine);
            case BoundExpression.JavaNew construction -> construction.arguments();
            case BoundExpression.JavaCall call -> javaCallOperands(call);
            case BoundExpression.OperatorCall call -> List.of(call.left(), call.right());
            case BoundExpression.UnaryOperatorCall call -> List.of(call.operand());
        };
    }

    /// Returns the operands of `compound`: the values of a construction in evaluation order, the struct whose field
    /// is read, the two compared values, or the operands of a vector operation in source order; a constant has
    /// none.
    public static List<BoundExpression> of(BoundExpression.Compound compound) {
        return switch (compound) {
            case BoundExpression.StructConstruction construction -> valuesOf(construction.values());
            case BoundExpression.VariantConstruction construction -> valuesOf(construction.values());
            case BoundExpression.FieldRead read -> List.of(read.target());
            case BoundExpression.CompoundEquality equality -> List.of(equality.left(), equality.right());
            case BoundExpression.CompoundConstant _ -> List.of();
            case BoundExpression.VectorOperation operation -> operation.operands();
        };
    }

    /// Returns the receiver of `read`, if it has one.
    public static List<BoundExpression> of(BoundExpression.JavaFieldRead read) {
        var receiver = read.receiver();
        return receiver == null ? List.of() : List.of(receiver);
    }

    /// Returns the operands of `store`: its receiver, if it has one, then the value stored.
    public static List<BoundExpression> of(BoundStatement.JavaFieldStore store) {
        var receiver = store.receiver();
        return receiver == null ? List.of(store.value()) : List.of(receiver, store.value());
    }

    /// Returns the operands of `lowered`, a statement only lowering creates: the sources of a scalar assignment, in
    /// order, the value written into a register, or the call a materialised call makes. A lowered `match` has none:
    /// its scrutinee is in locals, and its guards and blocks are not operands.
    public static List<BoundExpression> of(BoundStatement.Lowered lowered) {
        return switch (lowered) {
            case BoundStatement.ScalarAssignment assignment -> assignment.sources();
            case BoundStatement.RegisterWrite write -> List.of(write.value());
            case BoundStatement.LoweredMatch _ -> List.of();
            case BoundStatement.MaterialisedCall call -> List.of(call.call());
            case BoundStatement.ColumnWrite write -> List.of(write.storage(), write.index(), write.value());
            case BoundStatement.ExitCleanup _ -> List.of();
            case BoundStatement.Suspend suspend -> suspend.operand() == null ? List.of() : List.of(suspend.operand());
        };
    }

    /// Returns the operands of `lowered`, an expression only lowering creates: a switch's selector, then its cases;
    /// the components of a record construction; a register read, a record accessor and the read of a global
    /// variable's scalar have none.
    public static List<BoundExpression> of(BoundExpression.Lowered lowered) {
        return switch (lowered) {
            case BoundExpression.RegisterRead _, BoundExpression.RecordAccessor _, BoundExpression.GlobalScalarRead _ ->
                List.of();
            case BoundExpression.SwitchValue switchValue -> switchOperands(switchValue);
            case BoundExpression.RecordConstruction construction -> construction.components();
            case BoundExpression.RuntimeCall call -> call.operands();
            case BoundExpression.EmptyStorage _, BoundExpression.NewFunctionValue _ -> List.of();
            case BoundExpression.CaptureRead read -> List.of(read.value());
            case BoundExpression.HelperCall call -> call.operands();
            case BoundExpression.NewStorage storage -> List.of(storage.length());
            case BoundExpression.ColumnRead read -> List.of(read.storage(), read.index());
        };
    }

    /// Returns the operands of `collection`, an expression on collections, in evaluation order: a literal's
    /// elements, or its keys and values; the length, then the value of `filled`; the collection, then the index;
    /// the receiver, then the arguments; the indices of a changed place's path, then the arguments. The current
    /// value of a place has none; a text form's operand is its collection.
    public static List<BoundExpression> of(BoundExpression.CollectionExpression collection) {
        return switch (collection) {
            case BoundExpression.ListLiteral literal -> literal.elements();
            case BoundExpression.MapLiteral literal -> literal.operands();
            case BoundExpression.FilledCollection filled -> List.of(filled.length(), filled.value());
            case BoundExpression.CollectionText text -> List.of(text.collection());
            case BoundExpression.EmptyCollection _, BoundExpression.PlaceValue _ -> List.of();
            case BoundExpression.ElementRead read -> List.of(read.collection(), read.index());
            case BoundExpression.CollectionCall call -> {
                var operands = new ArrayList<BoundExpression>();
                operands.add(call.receiver());
                operands.addAll(call.arguments());
                yield operands;
            }
            case BoundExpression.CollectionChange change -> placeOperands(change.place(), change.arguments());
        };
    }

    /// Returns the indices of the path of `place`, in order, then `values`.
    public static List<BoundExpression> placeOperands(ElementPlace place, List<BoundExpression> values) {
        var operands = new ArrayList<BoundExpression>();
        for (var step : place.steps()) {
            if (step instanceof ElementPlace.PlaceStep.ElementStep element) {
                operands.add(element.index());
            }
        }
        operands.addAll(values);
        return operands;
    }

    private static List<BoundExpression> switchOperands(BoundExpression.SwitchValue switchValue) {
        var operands = new ArrayList<BoundExpression>();
        operands.add(switchValue.selector());
        operands.addAll(switchValue.cases());
        return operands;
    }

    private static List<BoundExpression> valuesOf(List<BoundFieldValue> fieldValues) {
        var values = new ArrayList<BoundExpression>();
        for (var value : fieldValues) {
            values.add(value.value());
        }
        return values;
    }

    private static List<BoundExpression> valueCallOperands(BoundExpression.ValueCall call) {
        var operands = new ArrayList<BoundExpression>();
        operands.add(call.callee());
        operands.addAll(call.arguments());
        return operands;
    }

    private static List<BoundExpression> javaCallOperands(BoundExpression.JavaCall call) {
        var receiver = call.receiver();
        if (receiver == null) {
            return call.arguments();
        }
        var operands = new ArrayList<BoundExpression>();
        operands.add(receiver);
        operands.addAll(call.arguments());
        return operands;
    }

    /// Returns the operands of `coroutine`: the arguments of a start; a join's result has none.
    private static List<BoundExpression> operandsOf(BoundExpression.CoroutineInvocation coroutine) {
        return switch (coroutine) {
            case BoundExpression.Start start -> start.arguments();
            case BoundExpression.JoinResult _ -> List.of();
        };
    }
}
