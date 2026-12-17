package be.imgn.script.internal.codegen;

import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.semantics.BoundBinaryOperator;
import be.imgn.script.internal.semantics.BoundExpression;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.OperatorInstruction;
import java.util.EnumMap;
import java.util.Map;

/// Emits arithmetic (`docs/language/06-expressions.md` 6.2), the bitwise operators (design 6.1) and string
/// concatenation.
///
/// Most operators map to one JVM instruction, whose semantics are the language's: `iadd` wraps, `fdiv` follows
/// IEEE 754. `i32` division and remainder call runtime helpers that trap on a zero divisor, and every `i64` operator
/// calls a [be.imgn.script.internal.runtime.support.LongArithmetic] helper that traps on overflow too; string
/// concatenation calls the runtime helper that is the allocation point for strings.
final class ArithmeticEmitter {

    private static final Map<BoundBinaryOperator, Opcode> SINGLE_INSTRUCTION_OPERATORS = singleInstructionOperators();

    /// The `i64` operators, each a call of the helper that traps where the exact result does not fit.
    private static final Map<BoundBinaryOperator, CompilerRuntime.RuntimeMember> LONG_OPERATORS = Map.of(
            BoundBinaryOperator.I64_ADD, CompilerRuntime.LONG_ADD,
            BoundBinaryOperator.I64_SUBTRACT, CompilerRuntime.LONG_SUBTRACT,
            BoundBinaryOperator.I64_MULTIPLY, CompilerRuntime.LONG_MULTIPLY,
            BoundBinaryOperator.I64_DIVIDE, CompilerRuntime.LONG_DIVIDE,
            BoundBinaryOperator.I64_REMAINDER, CompilerRuntime.LONG_REMAINDER);

    private final EmissionContext context;
    private final ExpressionEmitter expressions;

    ArithmeticEmitter(EmissionContext context, ExpressionEmitter expressions) {
        this.context = context;
        this.expressions = expressions;
    }

    static boolean handles(BoundBinaryOperator operator) {
        return SINGLE_INSTRUCTION_OPERATORS.containsKey(operator)
                || operator == BoundBinaryOperator.I32_DIVIDE
                || operator == BoundBinaryOperator.I32_REMAINDER
                || LONG_OPERATORS.containsKey(operator)
                || operator == BoundBinaryOperator.STRING_CONCATENATE;
    }

    void emitBinary(BoundExpression.Binary binary) {
        // Operands are evaluated left to right; the stack then holds: left, right.
        expressions.emit(binary.left());
        expressions.emit(binary.right());
        var opcode = SINGLE_INSTRUCTION_OPERATORS.get(binary.operator());
        if (opcode != null) {
            context.code().with(OperatorInstruction.of(opcode));
            return;
        }
        var longHelper = LONG_OPERATORS.get(binary.operator());
        if (longHelper != null) {
            emitTrappingHelper(binary, longHelper);
            return;
        }
        switch (binary.operator()) {
            case I32_DIVIDE -> emitTrappingHelper(binary, CompilerRuntime.INTEGER_DIVIDE);
            case I32_REMAINDER -> emitTrappingHelper(binary, CompilerRuntime.INTEGER_REMAINDER);
            case STRING_CONCATENATE -> RuntimeReferences.invokeRuntime(context, CompilerRuntime.STRINGS_CONCAT);
            default -> throw new IllegalArgumentException("not an arithmetic operator: " + binary.operator());
        }
    }

    /// Emits `-` and `~`; `~x` is `x ^ -1`.
    void emitPrefix(BoundExpression.Unary unary) {
        expressions.emit(unary.operand());
        switch (unary.operator()) {
            case I32_NEGATE -> context.code().ineg();
            case F32_NEGATE -> context.code().fneg();
            case I64_NEGATE -> {
                context.markLine(unary.operatorSpan());
                RuntimeReferences.invokeStatic(context.code(), CompilerRuntime.LONG_NEGATE);
            }
            case I32_BIT_NOT -> context.code().iconst_m1().ixor();
            default -> throw new IllegalArgumentException("not an arithmetic operator: " + unary.operator());
        }
    }

    /// Calls a helper that may trap, attributing the call to the operator's line so that the trap reports it.
    private void emitTrappingHelper(BoundExpression.Binary binary, CompilerRuntime.RuntimeMember helper) {
        context.markLine(binary.operatorSpan());
        RuntimeReferences.invokeStatic(context.code(), helper);
    }

    private static Map<BoundBinaryOperator, Opcode> singleInstructionOperators() {
        var operators = new EnumMap<BoundBinaryOperator, Opcode>(BoundBinaryOperator.class);
        operators.put(BoundBinaryOperator.I32_ADD, Opcode.IADD);
        operators.put(BoundBinaryOperator.I32_SUBTRACT, Opcode.ISUB);
        operators.put(BoundBinaryOperator.I32_MULTIPLY, Opcode.IMUL);
        operators.put(BoundBinaryOperator.F32_ADD, Opcode.FADD);
        operators.put(BoundBinaryOperator.F32_SUBTRACT, Opcode.FSUB);
        operators.put(BoundBinaryOperator.F32_MULTIPLY, Opcode.FMUL);
        operators.put(BoundBinaryOperator.F32_DIVIDE, Opcode.FDIV);
        operators.put(BoundBinaryOperator.F32_REMAINDER, Opcode.FREM);
        operators.put(BoundBinaryOperator.I32_BIT_AND, Opcode.IAND);
        operators.put(BoundBinaryOperator.I32_BIT_OR, Opcode.IOR);
        operators.put(BoundBinaryOperator.I32_BIT_XOR, Opcode.IXOR);
        // The JVM's shifts use the low five bits of the count, which is the language's rule (design 6.1).
        operators.put(BoundBinaryOperator.I32_SHIFT_LEFT, Opcode.ISHL);
        operators.put(BoundBinaryOperator.I32_SHIFT_RIGHT, Opcode.ISHR);
        operators.put(BoundBinaryOperator.I32_SHIFT_RIGHT_UNSIGNED, Opcode.IUSHR);
        return operators;
    }
}
