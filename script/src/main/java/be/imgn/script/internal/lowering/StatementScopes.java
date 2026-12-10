package be.imgn.script.internal.lowering;

import be.imgn.script.internal.semantics.BoundBlock;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.JavaPrimitiveType;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayList;
import java.util.List;

/// Scopes the hidden locals that lowering and spilling add for one statement to that statement (milestone 4 design
/// 7.5): the emitter frees a block's slots when the block ends, so the statements one statement becomes are kept in
/// a block of their own, and the next statement reuses their slots. Without it, every vector update of a function
/// would keep its operands' slots to the end of the method, until its local accesses all needed `wide`.
///
/// A variable the statement declares for the statements after it, such as the scalars of `let q = p + v;`, must
/// outlive that block: it is declared before it, holding the zero of its type, and the block assigns it. The last
/// statement of a list needs no scope, since the end of the list's own block frees its slots.
final class StatementScopes {

    private StatementScopes() {}

    /// Returns `parts`, the statements that `statement` became: in a block, after the declarations of the
    /// variables they declare for later statements, when they declare a hidden local; else unchanged. A statement
    /// that lowering wrote itself to declare a hidden local, such as a weight of `slerp` in the block whose value
    /// reads it, is that local's declaration for the statements after it: its parts are left unchanged.
    static List<BoundStatement> scoped(BoundStatement statement, List<BoundStatement> parts) {
        if (declaresHiddenLocal(List.of(statement)) || !declaresHiddenLocal(parts)) {
            return parts;
        }
        var span = statement.span();
        var scoped = new ArrayList<BoundStatement>();
        var inner = new ArrayList<BoundStatement>(parts.size());
        for (var part : parts) {
            if (part instanceof BoundStatement.VariableDeclaration declaration
                    && declaration.variable().kind() != LocalKind.HIDDEN) {
                var variable = declaration.variable();
                var declarationSpan = declaration.span();
                scoped.add(new BoundStatement.VariableDeclaration(
                        variable, zeroOf(variable.type(), declarationSpan), declarationSpan));
                inner.add(new BoundStatement.Assignment(variable, declaration.initializer(), declarationSpan));
            } else {
                inner.add(part);
            }
        }
        scoped.add(
                new BoundStatement.BlockStatement(new BoundBlock(inner, null, Completion.endsNormally(inner), span)));
        return scoped;
    }

    private static boolean declaresHiddenLocal(List<BoundStatement> parts) {
        for (var part : parts) {
            if (part instanceof BoundStatement.VariableDeclaration declaration
                    && declaration.variable().kind() == LocalKind.HIDDEN) {
                return true;
            }
        }
        return false;
    }

    /// Returns the zero of `type`, the type of a scalar variable that a script declares: `0`, `0.0`, `false` or
    /// `null`.
    private static BoundExpression zeroOf(Type type, SourceSpan span) {
        if (type == BuiltinType.F32) {
            return new BoundExpression.FloatLiteral(0, span);
        }
        if (type == BuiltinType.BOOL) {
            return new BoundExpression.BooleanLiteral(false, span);
        }
        if (type == BuiltinType.STRING || !(type instanceof BuiltinType)) {
            if (type instanceof JavaPrimitiveType) {
                throw new IllegalStateException("a script variable of the Java primitive type " + type);
            }
            return new BoundExpression.NullLiteral(span);
        }
        return new BoundExpression.IntegerLiteral(0, span);
    }
}
