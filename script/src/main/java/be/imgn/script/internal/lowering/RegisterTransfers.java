package be.imgn.script.internal.lowering;

import be.imgn.script.internal.layout.Layout;
import be.imgn.script.internal.layout.ScalarKind;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;

/// How a compound value crosses a return (milestone 4 design 7.4): the function returns the first scalar as its JVM
/// result and writes the others into the VM's return registers just before; its caller reads them all right after the
/// call. Register *k* of a kind holds the *k*-th scalar of that kind after the first scalar.
///
/// Nothing may run between the writes and the reads that consume them, so a register is written only with a constant
/// or a local's value, and read only into a hidden local.
final class RegisterTransfers {

    /// The name of the hidden variables that hold a call's scalars; hidden variables are never shown, so it is only
    /// for reading lowered trees.
    private static final String RESULT_NAME = "returned";

    /// The register index of the first scalar, which the JVM returns instead.
    private static final int NO_REGISTER = -1;

    private RegisterTransfers() {}

    /// Returns the statements that return the value whose scalars, in the order of `layout`, are `scalars`,
    /// each a literal or a read of a local: the register writes of the scalars after the first (rule 6), then
    /// the return of the first. A value without scalars, such as an engine struct without fields, returns
    /// nothing.
    static List<BoundStatement> returnOf(List<BoundExpression> scalars, Layout layout, SourceSpan span) {
        if (scalars.isEmpty()) {
            return List.of(new BoundStatement.Return(null, span));
        }
        var statements = new ArrayList<BoundStatement>();
        var registers = registerIndices(layout);
        for (var index = 1; index < scalars.size(); index++) {
            var kind = layout.scalars().get(index).kind();
            statements.add(new BoundStatement.RegisterWrite(kind, registers.get(index), scalars.get(index), span));
        }
        statements.add(new BoundStatement.Return(scalars.getFirst(), span));
        return Collections.unmodifiableList(statements);
    }

    /// Returns the value of `call`, a lowered call of a function, or of a support method that returns a compound
    /// value as one does, whose result has the layout `layout`, after `prelude`, which evaluates its arguments: the
    /// call's result and every register of the value are stored in hidden locals, whose reads are the value's
    /// scalars. Every register is read, used or not, so that a reference register never keeps an object alive.
    static Expansion callResult(List<BoundStatement> prelude, BoundExpression.Invocation call, Layout layout) {
        var span = call.span();
        var statements = new ArrayList<>(prelude);
        var scalars = new ArrayList<BoundExpression>();
        if (layout.scalarCount() == 0) {
            // The method returns nothing: the call runs for its effects alone.
            statements.add(new BoundStatement.ExpressionStatement(call, span));
            return new Expansion(statements, scalars, true);
        }
        var registers = registerIndices(layout);
        for (var index = 0; index < layout.scalarCount(); index++) {
            var scalar = layout.scalars().get(index);
            var hidden = new LocalVariable(RESULT_NAME, scalar.type(), LocalKind.HIDDEN, span);
            BoundExpression value = index == 0
                    ? call
                    : new BoundExpression.RegisterRead(scalar.kind(), registers.get(index), scalar.type(), span);
            statements.add(new BoundStatement.VariableDeclaration(hidden, value, span));
            scalars.add(new BoundExpression.LocalRead(hidden, span));
        }
        return new Expansion(statements, scalars, true);
    }

    /// Returns, for each scalar of `layout`, the register that carries it: [#NO_REGISTER] for the first, which the JVM
    /// returns, and for each other, how many scalars of its kind come before it, after the first.
    private static List<Integer> registerIndices(Layout layout) {
        var indices = new ArrayList<Integer>();
        var nextRegisters = new EnumMap<ScalarKind, Integer>(ScalarKind.class);
        indices.add(NO_REGISTER);
        for (var index = 1; index < layout.scalarCount(); index++) {
            var kind = layout.scalars().get(index).kind();
            var register = nextRegisters.getOrDefault(kind, 0);
            indices.add(register);
            nextRegisters.put(kind, register + 1);
        }
        return indices;
    }
}
