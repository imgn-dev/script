package be.imgn.script.internal.runtime;

import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.Label;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.ExceptionCatch;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LabelTarget;
import java.util.ArrayList;
import java.util.List;

/// Checks the handlers of a method's code that catch a [StackOverflowError] (milestone 5 design 5.3): the only
/// one the compiler emits follows a call of a collection's equality helper, and throws at once the trap that
/// [CompilerRuntime#OVERFLOWS_TRAP] returns for the overflow. So each such handler's code must start with that
/// call, then `athrow`: no handler may let script code go on after an overflow.
final class OverflowHandlerAudit {

    private static final String VIOLATION =
            "a StackOverflowError handler must throw the trap of Overflows.trap at once";

    private final List<Label> handlers = new ArrayList<>();
    private final List<String> violations;

    /// How far the code of the handler being checked has been found to be right.
    private Progress progress = Progress.OUTSIDE;

    private OverflowHandlerAudit(CodeModel code, List<String> violations) {
        this.violations = violations;
        for (var handler : code.exceptionHandlers()) {
            if (catchesOverflow(handler)) {
                handlers.add(handler.handler());
            }
        }
    }

    /// Adds to `violations` one entry for each handler of `code` that catches a [StackOverflowError] and does
    /// not throw the trap of [CompilerRuntime#OVERFLOWS_TRAP] at once.
    static void audit(CodeModel code, List<String> violations) {
        var audit = new OverflowHandlerAudit(code, violations);
        if (audit.handlers.isEmpty()) {
            return;
        }
        for (var element : code) {
            audit.visit(element);
        }
        if (audit.progress != Progress.OUTSIDE) {
            violations.add(VIOLATION);
        }
    }

    /// Returns whether `handler` catches a [StackOverflowError].
    static boolean catchesOverflow(ExceptionCatch handler) {
        return handler.catchType()
                .map(type -> type.asSymbol().equals(CompilerRuntime.STACK_OVERFLOW_ERROR))
                .orElse(false);
    }

    private void visit(CodeElement element) {
        if (element instanceof LabelTarget target && handlers.contains(target.label())) {
            if (progress != Progress.OUTSIDE) {
                violations.add(VIOLATION);
            }
            progress = Progress.AFTER_LABEL;
        } else if (element instanceof Instruction instruction && progress != Progress.OUTSIDE) {
            check(instruction);
        }
    }

    private void check(Instruction instruction) {
        var expected =
                progress == Progress.AFTER_LABEL ? isTrapCall(instruction) : instruction.opcode() == Opcode.ATHROW;
        if (!expected) {
            violations.add(VIOLATION);
            progress = Progress.OUTSIDE;
            return;
        }
        progress = progress == Progress.AFTER_LABEL ? Progress.AFTER_CALL : Progress.OUTSIDE;
    }

    /// Where the check of a handler stands: outside every handler, after its label, after its call.
    private enum Progress {
        OUTSIDE,
        AFTER_LABEL,
        AFTER_CALL
    }

    private static boolean isTrapCall(Instruction instruction) {
        if (!(instruction instanceof InvokeInstruction invoke) || invoke.opcode() != Opcode.INVOKESTATIC) {
            return false;
        }
        var member = CompilerRuntime.OVERFLOWS_TRAP;
        var method = invoke.method();
        return method.owner().asSymbol().equals(member.owner())
                && method.name().equalsString(member.name())
                && method.type().equalsString(member.type().descriptorString());
    }
}
