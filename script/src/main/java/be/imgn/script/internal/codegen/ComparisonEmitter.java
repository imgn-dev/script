package be.imgn.script.internal.codegen;

import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.semantics.BoundBinaryOperator;
import be.imgn.script.internal.semantics.BoundExpression;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.OperatorInstruction;
import java.util.EnumMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// Emits comparisons and equality (`docs/language/06-expressions.md` 6.3; string ordering, design 6.1), leaving `1`
/// or `0` on the stack.
///
/// `f32` comparisons need care with NaN. `fcmpl` pushes -1 and `fcmpg` pushes 1 when an operand is NaN, so `<` and
/// `<=` use `fcmpg` (NaN then fails `< 0` and `<= 0`) and `>`, `>=`, `==`, `!=` use `fcmpl` (NaN fails `> 0`, `>= 0`
/// and `== 0`, and passes `!= 0`). Every comparison with NaN is then false except `!=`, as the language requires.
///
/// Equality of references (milestone 3 design 3.3) compares identity with `if_acmpeq`, or tests a value against the
/// literal `null` with `ifnull` without pushing the literal; `string?` values compare by content through
/// `Strings.equalsNullable`.
final class ComparisonEmitter {

    private static final Map<BoundBinaryOperator, BranchingComparison> BRANCHING_COMPARISONS = branchingComparisons();

    /// The branch on the result of `String.compareTo` for each string ordering: the order holds when the result is
    /// below, at most, above or at least zero.
    private static final Map<BoundBinaryOperator, Opcode> STRING_ORDERINGS = Map.of(
            BoundBinaryOperator.STRING_LESS, Opcode.IFLT,
            BoundBinaryOperator.STRING_LESS_OR_EQUAL, Opcode.IFLE,
            BoundBinaryOperator.STRING_GREATER, Opcode.IFGT,
            BoundBinaryOperator.STRING_GREATER_OR_EQUAL, Opcode.IFGE);

    /// The branch taken when a reference equality holds: on two references, or on one reference and `null`.
    private static final Map<BoundBinaryOperator, ReferenceBranches> REFERENCE_EQUALITIES = Map.of(
            BoundBinaryOperator.REFERENCE_EQUAL, new ReferenceBranches(Opcode.IF_ACMPEQ, Opcode.IFNULL),
            BoundBinaryOperator.REFERENCE_NOT_EQUAL, new ReferenceBranches(Opcode.IF_ACMPNE, Opcode.IFNONNULL));

    private final EmissionContext context;
    private final ExpressionEmitter expressions;

    ComparisonEmitter(EmissionContext context, ExpressionEmitter expressions) {
        this.context = context;
        this.expressions = expressions;
    }

    static boolean handles(BoundBinaryOperator operator) {
        return BRANCHING_COMPARISONS.containsKey(operator)
                || STRING_ORDERINGS.containsKey(operator)
                || REFERENCE_EQUALITIES.containsKey(operator)
                || isNullableStringEquality(operator)
                || operator == BoundBinaryOperator.STRING_EQUAL
                || operator == BoundBinaryOperator.STRING_NOT_EQUAL;
    }

    void emitComparison(BoundExpression.Binary comparison) {
        var referenceEquality = REFERENCE_EQUALITIES.get(comparison.operator());
        if (referenceEquality != null) {
            emitReferenceEquality(comparison, referenceEquality);
            return;
        }
        // Stack after the operands: left, right.
        expressions.emit(comparison.left());
        expressions.emit(comparison.right());
        var branching = BRANCHING_COMPARISONS.get(comparison.operator());
        var stringOrdering = STRING_ORDERINGS.get(comparison.operator());
        if (branching != null) {
            emitBranchingComparison(branching);
        } else if (stringOrdering != null) {
            // Stack: left, right -> their order by UTF-16 code unit, below, at or above zero.
            RuntimeReferences.invokeRuntime(context, CompilerRuntime.STRING_COMPARE_TO);
            emitBranchingComparison(new BranchingComparison(null, stringOrdering));
        } else if (isNullableStringEquality(comparison.operator())) {
            emitNullableStringEquality(comparison.operator() == BoundBinaryOperator.NULLABLE_STRING_NOT_EQUAL);
        } else {
            emitStringEquality(comparison.operator() == BoundBinaryOperator.STRING_NOT_EQUAL);
        }
    }

    /// Emits `==` or `!=` on references: a test of the other operand when one is the literal `null`, else a
    /// comparison of the two references. Skipping the literal changes nothing observable, since it has no effect.
    private void emitReferenceEquality(BoundExpression.Binary comparison, ReferenceBranches branches) {
        var left = comparison.left();
        var right = comparison.right();
        if (right instanceof BoundExpression.NullLiteral || left instanceof BoundExpression.NullLiteral) {
            // Stack: the operand that is not the literal.
            expressions.emit(right instanceof BoundExpression.NullLiteral ? left : right);
            emitBranchingComparison(new BranchingComparison(null, branches.withNull()));
        } else {
            // Stack: left, right.
            expressions.emit(left);
            expressions.emit(right);
            emitBranchingComparison(new BranchingComparison(null, branches.withReference()));
        }
    }

    private static boolean isNullableStringEquality(BoundBinaryOperator operator) {
        return operator == BoundBinaryOperator.NULLABLE_STRING_EQUAL
                || operator == BoundBinaryOperator.NULLABLE_STRING_NOT_EQUAL;
    }

    private void emitNullableStringEquality(boolean negate) {
        // Stack: left, right -> 1 if both are null or have the same content, else 0.
        RuntimeReferences.invokeRuntime(context, CompilerRuntime.STRINGS_EQUALS_NULLABLE);
        if (negate) {
            // Flip the 0/1 result.
            context.code().iconst_1().ixor();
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
        RuntimeReferences.invokeRuntime(context, CompilerRuntime.STRING_EQUALS);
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
        comparisons.put(BoundBinaryOperator.I64_LESS, new BranchingComparison(Opcode.LCMP, Opcode.IFLT));
        comparisons.put(BoundBinaryOperator.I64_LESS_OR_EQUAL, new BranchingComparison(Opcode.LCMP, Opcode.IFLE));
        comparisons.put(BoundBinaryOperator.I64_GREATER, new BranchingComparison(Opcode.LCMP, Opcode.IFGT));
        comparisons.put(BoundBinaryOperator.I64_GREATER_OR_EQUAL, new BranchingComparison(Opcode.LCMP, Opcode.IFGE));
        comparisons.put(BoundBinaryOperator.I64_EQUAL, new BranchingComparison(Opcode.LCMP, Opcode.IFEQ));
        comparisons.put(BoundBinaryOperator.I64_NOT_EQUAL, new BranchingComparison(Opcode.LCMP, Opcode.IFNE));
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
    /// @param floatCompareOpcode `fcmpl` or `fcmpg` for `f32` operands, `lcmp` for `i64` ones, `null` for `i32` and
    ///     `bool`
    /// @param branchOpcode the branch taken when the comparison holds
    private record BranchingComparison(@Nullable Opcode floatCompareOpcode, Opcode branchOpcode) {}

    /// The branches of a reference equality.
    ///
    /// @param withReference the branch taken when it holds between two references
    /// @param withNull the branch taken when it holds between a reference and `null`
    private record ReferenceBranches(Opcode withReference, Opcode withNull) {}
}
