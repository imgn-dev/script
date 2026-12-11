package be.imgn.script.internal.lowering;

import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.runtime.CompilerRuntime.RuntimeMember;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.MapType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.syntax.SourceSpan;
import java.lang.constant.ClassDesc;
import java.util.List;

/// The lowered nodes of the calls generated code makes into the runtime of collections (milestone 5 design
/// 8.2): the counting operations of design 2.3, the pin stack's methods, and the storages' methods, each on the
/// counted class of its operand's type: `ColumnStorage` for arrays and lists, `MapStorage` for maps,
/// `FunctionValue` for functions (milestone 6 design F1).
final class RuntimeCalls {

    private RuntimeCalls() {}

    /// Returns a read of `variable` at `span`.
    static BoundExpression read(LocalVariable variable, SourceSpan span) {
        return new BoundExpression.LocalRead(variable, span);
    }

    /// Returns a call of the static or instance method `member` on `operands`, the receiver first for an instance
    /// method, whose result has the type `type`.
    static BoundExpression call(RuntimeMember member, Type type, SourceSpan span, BoundExpression... operands) {
        return new BoundExpression.RuntimeCall(member, List.of(operands), false, type, span);
    }

    /// Returns a call of the method `member` of the VM's pin stack on `operands`.
    static BoundExpression onPinStack(RuntimeMember member, Type type, SourceSpan span, BoundExpression... operands) {
        return new BoundExpression.RuntimeCall(member, List.of(operands), true, type, span);
    }

    /// Returns the statement that evaluates `expression` for its effect.
    static BoundStatement statement(BoundExpression expression) {
        return new BoundStatement.ExpressionStatement(expression, expression.span());
    }

    /// Returns `member`, a member of `ColumnStorage`, the pin stack or the borrow checker on a `ColumnStorage`,
    /// or its counterpart on a `MapStorage` when `type` is a map type (milestone 5 design 8.2), or on a
    /// `FunctionValue` when it is a function type (milestone 6 design F1).
    static RuntimeMember storageMember(RuntimeMember member, Type type) {
        return CompilerRuntime.forStorage(member, countedClassOf(type));
    }

    /// Returns the runtime class of the counted objects of `type`, a counted type.
    private static ClassDesc countedClassOf(Type type) {
        return switch (type) {
            case MapType _ -> CompilerRuntime.MAP_STORAGE;
            case FunctionType _ -> CompilerRuntime.FUNCTION_VALUE;
            default -> CompilerRuntime.COLUMN_STORAGE;
        };
    }

    /// Returns the call of `member`, or of its counterpart on a `MapStorage` when `storage`, its first operand, is a
    /// map ([#storageMember(RuntimeMember, Type)]).
    static BoundExpression onStorage(RuntimeMember member, Type type, SourceSpan span, BoundExpression storage) {
        return call(storageMember(member, storage.type()), type, span, storage);
    }

    /// Returns `ColumnStorage.retain(value)` or `MapStorage.retain(value)`: the value with one more holder (R1).
    static BoundExpression retain(BoundExpression value) {
        return call(
                storageMember(CompilerRuntime.COLUMN_STORAGE_RETAIN, value.type()), value.type(), value.span(), value);
    }

    /// Returns `owned = ColumnStorage.release(owned)`: the release of the counted reference `owned` holds, which sets
    /// it to `null` (design 5.4 rule 6).
    static BoundStatement release(LocalVariable owned, SourceSpan span) {
        var released = call(
                storageMember(CompilerRuntime.COLUMN_STORAGE_RELEASE, owned.type()),
                owned.type(),
                span,
                read(owned, span));
        return new BoundStatement.Assignment(owned, released, span);
    }

    /// Returns the release of `value`, a storage held by no counted local: its result is discarded.
    static BoundStatement releaseValue(BoundExpression value) {
        return statement(call(
                storageMember(CompilerRuntime.COLUMN_STORAGE_RELEASE, value.type()),
                value.type(),
                value.span(),
                value));
    }

    /// Returns `source = null`: the end of a move out of `source`, which never releases what it held (R1).
    static BoundStatement clear(LocalVariable source, SourceSpan span) {
        return new BoundStatement.Assignment(source, new BoundExpression.NullLiteral(span), span);
    }

    /// Returns the pin stack's `depth()`, recorded before an operation's first protection.
    static BoundExpression depth(SourceSpan span) {
        return onPinStack(CompilerRuntime.PIN_STACK_DEPTH, BuiltinType.I32, span);
    }

    /// Returns the pin stack's `unwindTo(depth)`, which ends the protections an operation made.
    static BoundStatement unwindTo(LocalVariable depth, SourceSpan span) {
        return statement(onPinStack(CompilerRuntime.PIN_STACK_UNWIND_TO, BuiltinType.UNIT, span, read(depth, span)));
    }

    /// Returns the pin stack's `protect(storage)` (R3).
    static BoundStatement protect(BoundExpression storage) {
        return statement(onPinStack(
                storageMember(CompilerRuntime.PIN_STACK_PROTECT, storage.type()),
                BuiltinType.UNIT,
                storage.span(),
                storage));
    }

    /// Returns the pin stack's `pin(storage)`, for a collection on the path of a `for var` loop (design 3.2).
    static BoundStatement pin(BoundExpression storage) {
        return statement(onPinStack(
                storageMember(CompilerRuntime.PIN_STACK_PIN, storage.type()),
                BuiltinType.UNIT,
                storage.span(),
                storage));
    }

    /// Adds to `statements` `ColumnStorage.requireReplaceable(old)`, the check before a store overwrites a
    /// place holding `old` (design 5.4 rule 3), unless `old` is a function value, which is never pinned or lent
    /// (milestone 6 design F2).
    static void addReplaceableCheck(List<BoundStatement> statements, BoundExpression old) {
        if (old.type() instanceof FunctionType) {
            return;
        }
        statements.add(statement(call(
                storageMember(CompilerRuntime.COLUMN_STORAGE_REQUIRE_REPLACEABLE, old.type()),
                BuiltinType.UNIT,
                old.span(),
                old)));
    }

    /// Returns an integer literal: a line, a column number or an index.
    static BoundExpression integer(int value, SourceSpan span) {
        return new BoundExpression.IntegerLiteral(value, span);
    }
}
