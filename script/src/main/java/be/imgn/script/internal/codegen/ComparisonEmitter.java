package be.imgn.script.internal.codegen;

import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.semantics.BoundBinaryOperator;
import be.imgn.script.internal.semantics.BoundExpression;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.OperatorInstruction;
import java.util.EnumMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// Emits comparisons and equality (LANGUAGE.md 6.3; string ordering, design 6.1), leaving `1` or `0` on the stack.
///
/// `f32` comparisons need care with NaN. `fcmpl` pushes -1 and `fcmpg` pushes 1 when an operand is NaN, so `<` and
/// `<=` use `fcmpg` (NaN then fails `< 0` and `<= 0`) and `>`, `>=`, `==`, `!=` use `fcmpl` (NaN fails `> 0`, `>= 0`
/// and `== 0`, and passes `!= 0`). Every comparison with NaN is then false except `!=`, as the language requires.
final class ComparisonEmitter {

    private static final Map<BoundBinaryOperator, BranchingComparison> BRANCHING_COMPARISONS = branchingComparisons();

    /// The branch on the result of `String.compareTo` for each string ordering: the order holds when the result is
    /// below, at most, above or at least zero.
    private static final Map<BoundBinaryOperator, Opcode> STRING_ORDERINGS = Map.of(
            BoundBinaryOperator.STRING_LESS, Opcode.IFLT,
            BoundBinaryOperator.STRING_LESS_OR_EQUAL, Opcode.IFLE,
            BoundBinaryOperator.STRING_GREATER, Opcode.IFGT,
            BoundBinaryOperator.STRING_GREATER_OR_EQUAL, Opcode.IFGE);

    private final EmissionContext context;
    private final ExpressionEmitter expressions;

    ComparisonEmitter(EmissionContext context, ExpressionEmitter expressions) {
        this.context = context;
        this.expressions = expressions;
    }

    static boolean handles(BoundBinaryOperator operator) {
        return BRANCHING_COMPARISONS.containsKey(operator)
                || STRING_ORDERINGS.containsKey(operator)
                || operator == BoundBinaryOperator.STRING_EQUAL
                || operator == BoundBinaryOperator.STRING_NOT_EQUAL;
    }

    void emitComparison(BoundExpression.Binary comparison) {
        // Stack after the operands: left, right.
        expressions.emit(comparison.left());
        expressions.emit(comparison.right());
        var branching = BRANCHING_COMPARISONS.get(comparison.operator());
        var stringOrdering = STRING_ORDERINGS.get(comparison.operator());
        if (branching != null) {
            emitBranchingComparison(branching);
        } else if (stringOrdering != null) {
            // Stack: left, right -> their order by UTF-16 code unit, below, at or above zero.
            RuntimeReferences.invokeVirtual(context.code(), CompilerRuntime.STRING_COMPARE_TO);
            emitBranchingComparison(new BranchingComparison(null, stringOrdering));
        } else {
            emitStringEquality(comparison.operator() == BoundBinaryOperator.STRING_NOT_EQUAL);
        }
    }

    private void emitBranchingComparison(BranchingComparison comparison) {
        var code = context.code();
        var floatCompare = comparison.floatCompareOpcode();
        if (floatCompare != null) {
            // Stack: left, right -> -1, 0 or 1.
            code.with(OperatorInstruction.of(floatCompare));
        }
        // Branch on the operands (or on the fcmp result), leaving 1 when the comparison holds and 0 otherwise.
        var comparisonHolds = code.newLabel();
        var end = code.newLabel();
        code.branch(comparison.branchOpcode(), comparisonHolds);
        code.iconst_0();
        code.goto_(end);
        code.labelBinding(comparisonHolds);
        code.iconst_1();
        code.labelBinding(end);
    }

    private void emitStringEquality(boolean negate) {
        // Stack: left, right -> 1 if the strings have the same content, else 0. The left operand is never null.
        RuntimeReferences.invokeVirtual(context.code(), CompilerRuntime.STRING_EQUALS);
        if (negate) {
            // Flip the 0/1 result.
            context.code().iconst_1().ixor();
        }
    }

    private static Map<BoundBinaryOperator, BranchingComparison> branchingComparisons() {
        var comparisons = new EnumMap<BoundBinaryOperator, BranchingComparison>(BoundBinaryOperator.class);
        comparisons.put(BoundBinaryOperator.I32_LESS, new BranchingComparison(null, Opcode.IF_ICMPLT));
        comparisons.put(BoundBinaryOperator.I32_LESS_OR_EQUAL, new BranchingComparison(null, Opcode.IF_ICMPLE));
        comparisons.put(BoundBinaryOperator.I32_GREATER, new BranchingComparison(null, Opcode.IF_ICMPGT));
        comparisons.put(BoundBinaryOperator.I32_GREATER_OR_EQUAL, new BranchingComparison(null, Opcode.IF_ICMPGE));
        comparisons.put(BoundBinaryOperator.I32_EQUAL, new BranchingComparison(null, Opcode.IF_ICMPEQ));
        comparisons.put(BoundBinaryOperator.I32_NOT_EQUAL, new BranchingComparison(null, Opcode.IF_ICMPNE));
        comparisons.put(BoundBinaryOperator.BOOL_EQUAL, new BranchingComparison(null, Opcode.IF_ICMPEQ));
        comparisons.put(BoundBinaryOperator.BOOL_NOT_EQUAL, new BranchingComparison(null, Opcode.IF_ICMPNE));
        comparisons.put(BoundBinaryOperator.F32_LESS, new BranchingComparison(Opcode.FCMPG, Opcode.IFLT));
        comparisons.put(BoundBinaryOperator.F32_LESS_OR_EQUAL, new BranchingComparison(Opcode.FCMPG, Opcode.IFLE));
        comparisons.put(BoundBinaryOperator.F32_GREATER, new BranchingComparison(Opcode.FCMPL, Opcode.IFGT));
        comparisons.put(BoundBinaryOperator.F32_GREATER_OR_EQUAL, new BranchingComparison(Opcode.FCMPL, Opcode.IFGE));
        comparisons.put(BoundBinaryOperator.F32_EQUAL, new BranchingComparison(Opcode.FCMPL, Opcode.IFEQ));
        comparisons.put(BoundBinaryOperator.F32_NOT_EQUAL, new BranchingComparison(Opcode.FCMPL, Opcode.IFNE));
        return comparisons;
    }

    /// How to emit a comparison that ends in a conditional branch.
    ///
    /// @param floatCompareOpcode `fcmpl` or `fcmpg` for `f32` operands, `null` for `i32` and `bool`
    /// @param branchOpcode the branch taken when the comparison holds
    private record BranchingComparison(@Nullable Opcode floatCompareOpcode, Opcode branchOpcode) {}
}
