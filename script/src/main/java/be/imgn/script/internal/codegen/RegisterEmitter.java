package be.imgn.script.internal.codegen;

import be.imgn.script.internal.layout.ScalarKind;
import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.runtime.CompilerRuntime.RuntimeMember;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundStatement;
import java.lang.constant.ConstantDescs;

/// Emits the transfers of scalars through the VM's return registers (milestone 4 design 7.4): the registers object,
/// a linkage constant, then the register's index as a constant operand of an accessor call. Generated code never
/// touches the registers' arrays.
final class RegisterEmitter {

    private final EmissionContext context;
    private final ExpressionEmitter expressions;

    RegisterEmitter(EmissionContext context, ExpressionEmitter expressions) {
        this.context = context;
        this.expressions = expressions;
    }

    /// Emits the read of a register, right after a call: a reference read takes the register, which clears it, and
    /// casts its value to the scalar's class.
    void emitRead(BoundExpression.RegisterRead read) {
        // Stack: registers, index.
        RuntimeReferences.loadReturnRegisters(context);
        context.code().loadConstant(read.index());
        // Stack: value.
        RuntimeReferences.invokeVirtual(context.code(), readerOf(read.kind()));
        if (read.kind() == ScalarKind.REFERENCE) {
            var valueClass = JvmTypes.descriptorOf(read.type());
            if (!valueClass.equals(ConstantDescs.CD_Object)) {
                // Stack: value, as an Object -> value, of its class.
                context.code().checkcast(valueClass);
            }
        }
    }

    /// Emits the write of a register, just before a return.
    void emitWrite(BoundStatement.RegisterWrite write) {
        // Stack: registers, index, value.
        RuntimeReferences.loadReturnRegisters(context);
        context.code().loadConstant(write.index());
        expressions.emit(write.value());
        // Stack: empty.
        RuntimeReferences.invokeVirtual(context.code(), writerOf(write.kind()));
    }

    private static RuntimeMember readerOf(ScalarKind kind) {
        return switch (kind) {
            case INT -> CompilerRuntime.RETURN_REGISTERS_GET_INT;
            case FLOAT -> CompilerRuntime.RETURN_REGISTERS_GET_FLOAT;
            case LONG -> CompilerRuntime.RETURN_REGISTERS_GET_LONG;
            case REFERENCE -> CompilerRuntime.RETURN_REGISTERS_TAKE_REFERENCE;
        };
    }

    private static RuntimeMember writerOf(ScalarKind kind) {
        return switch (kind) {
            case INT -> CompilerRuntime.RETURN_REGISTERS_SET_INT;
            case FLOAT -> CompilerRuntime.RETURN_REGISTERS_SET_FLOAT;
            case LONG -> CompilerRuntime.RETURN_REGISTERS_SET_LONG;
            case REFERENCE -> CompilerRuntime.RETURN_REGISTERS_SET_REFERENCE;
        };
    }
}
