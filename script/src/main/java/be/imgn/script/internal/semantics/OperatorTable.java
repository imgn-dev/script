package be.imgn.script.internal.semantics;

import static be.imgn.script.internal.semantics.BuiltinType.BOOL;
import static be.imgn.script.internal.semantics.BuiltinType.F32;
import static be.imgn.script.internal.semantics.BuiltinType.I32;
import static be.imgn.script.internal.semantics.BuiltinType.STRING;

import be.imgn.script.internal.syntax.BinaryOperator;
import be.imgn.script.internal.syntax.UnaryOperator;
import java.util.HashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// Which operators apply to which operand types, and what they produce (`docs/language/06-expressions.md`
/// 6.2–6.5; design 6.1).
///
/// The table replaces a large `switch` in the checker: resolving an operator is one map lookup, and a missing entry
/// means the operator does not apply to those types.
final class OperatorTable {

    private static final Map<BinarySignature, BinaryResolution> BINARY_OPERATORS = buildBinaryOperators();
    private static final Map<UnarySignature, UnaryResolution> UNARY_OPERATORS = buildUnaryOperators();

    private OperatorTable() {}

    /// Returns how `operator` applies to operands of types `left` and `right`, or `null` if it does not apply: from
    /// the table, else as an equality on references ([ReferenceEquality]).
    static @Nullable BinaryResolution resolveBinary(BinaryOperator operator, Type left, Type right) {
        var resolution = BINARY_OPERATORS.get(new BinarySignature(operator, left, right));
        return resolution != null ? resolution : ReferenceEquality.resolve(operator, left, right);
    }

    static @Nullable UnaryResolution resolveUnary(UnaryOperator operator, Type operand) {
        return UNARY_OPERATORS.get(new UnarySignature(operator, operand));
    }

    private static Map<BinarySignature, BinaryResolution> buildBinaryOperators() {
        var table = new HashMap<BinarySignature, BinaryResolution>();
        addArithmetic(table);
        addComparisons(table);
        addEqualities(table);
        addBitwise(table);
        add(table, BinaryOperator.ADD, STRING, BoundBinaryOperator.STRING_CONCATENATE, STRING);
        add(table, BinaryOperator.AND, BOOL, BoundBinaryOperator.BOOL_AND, BOOL);
        add(table, BinaryOperator.OR, BOOL, BoundBinaryOperator.BOOL_OR, BOOL);
        return Map.copyOf(table);
    }

    private static void addArithmetic(Map<BinarySignature, BinaryResolution> table) {
        add(table, BinaryOperator.ADD, I32, BoundBinaryOperator.I32_ADD, I32);
        add(table, BinaryOperator.SUBTRACT, I32, BoundBinaryOperator.I32_SUBTRACT, I32);
        add(table, BinaryOperator.MULTIPLY, I32, BoundBinaryOperator.I32_MULTIPLY, I32);
        add(table, BinaryOperator.DIVIDE, I32, BoundBinaryOperator.I32_DIVIDE, I32);
        add(table, BinaryOperator.REMAINDER, I32, BoundBinaryOperator.I32_REMAINDER, I32);
        add(table, BinaryOperator.ADD, F32, BoundBinaryOperator.F32_ADD, F32);
        add(table, BinaryOperator.SUBTRACT, F32, BoundBinaryOperator.F32_SUBTRACT, F32);
        add(table, BinaryOperator.MULTIPLY, F32, BoundBinaryOperator.F32_MULTIPLY, F32);
        add(table, BinaryOperator.DIVIDE, F32, BoundBinaryOperator.F32_DIVIDE, F32);
        add(table, BinaryOperator.REMAINDER, F32, BoundBinaryOperator.F32_REMAINDER, F32);
    }

    private static void addComparisons(Map<BinarySignature, BinaryResolution> table) {
        add(table, BinaryOperator.LESS, I32, BoundBinaryOperator.I32_LESS, BOOL);
        add(table, BinaryOperator.LESS_OR_EQUAL, I32, BoundBinaryOperator.I32_LESS_OR_EQUAL, BOOL);
        add(table, BinaryOperator.GREATER, I32, BoundBinaryOperator.I32_GREATER, BOOL);
        add(table, BinaryOperator.GREATER_OR_EQUAL, I32, BoundBinaryOperator.I32_GREATER_OR_EQUAL, BOOL);
        add(table, BinaryOperator.LESS, F32, BoundBinaryOperator.F32_LESS, BOOL);
        add(table, BinaryOperator.LESS_OR_EQUAL, F32, BoundBinaryOperator.F32_LESS_OR_EQUAL, BOOL);
        add(table, BinaryOperator.GREATER, F32, BoundBinaryOperator.F32_GREATER, BOOL);
        add(table, BinaryOperator.GREATER_OR_EQUAL, F32, BoundBinaryOperator.F32_GREATER_OR_EQUAL, BOOL);
        add(table, BinaryOperator.LESS, STRING, BoundBinaryOperator.STRING_LESS, BOOL);
        add(table, BinaryOperator.LESS_OR_EQUAL, STRING, BoundBinaryOperator.STRING_LESS_OR_EQUAL, BOOL);
        add(table, BinaryOperator.GREATER, STRING, BoundBinaryOperator.STRING_GREATER, BOOL);
        add(table, BinaryOperator.GREATER_OR_EQUAL, STRING, BoundBinaryOperator.STRING_GREATER_OR_EQUAL, BOOL);
    }

    private static void addEqualities(Map<BinarySignature, BinaryResolution> table) {
        add(table, BinaryOperator.EQUAL, I32, BoundBinaryOperator.I32_EQUAL, BOOL);
        add(table, BinaryOperator.NOT_EQUAL, I32, BoundBinaryOperator.I32_NOT_EQUAL, BOOL);
        add(table, BinaryOperator.EQUAL, F32, BoundBinaryOperator.F32_EQUAL, BOOL);
        add(table, BinaryOperator.NOT_EQUAL, F32, BoundBinaryOperator.F32_NOT_EQUAL, BOOL);
        add(table, BinaryOperator.EQUAL, BOOL, BoundBinaryOperator.BOOL_EQUAL, BOOL);
        add(table, BinaryOperator.NOT_EQUAL, BOOL, BoundBinaryOperator.BOOL_NOT_EQUAL, BOOL);
        add(table, BinaryOperator.EQUAL, STRING, BoundBinaryOperator.STRING_EQUAL, BOOL);
        add(table, BinaryOperator.NOT_EQUAL, STRING, BoundBinaryOperator.STRING_NOT_EQUAL, BOOL);
    }

    private static void addBitwise(Map<BinarySignature, BinaryResolution> table) {
        add(table, BinaryOperator.BIT_AND, I32, BoundBinaryOperator.I32_BIT_AND, I32);
        add(table, BinaryOperator.BIT_OR, I32, BoundBinaryOperator.I32_BIT_OR, I32);
        add(table, BinaryOperator.BIT_XOR, I32, BoundBinaryOperator.I32_BIT_XOR, I32);
        add(table, BinaryOperator.SHIFT_LEFT, I32, BoundBinaryOperator.I32_SHIFT_LEFT, I32);
        add(table, BinaryOperator.SHIFT_RIGHT, I32, BoundBinaryOperator.I32_SHIFT_RIGHT, I32);
        add(table, BinaryOperator.SHIFT_RIGHT_UNSIGNED, I32, BoundBinaryOperator.I32_SHIFT_RIGHT_UNSIGNED, I32);
    }

    /// Adds an operator whose two operands have the same type.
    private static void add(
            Map<BinarySignature, BinaryResolution> table,
            BinaryOperator operator,
            Type operandType,
            BoundBinaryOperator boundOperator,
            Type resultType) {
        table.put(
                new BinarySignature(operator, operandType, operandType),
                new BinaryResolution(boundOperator, resultType));
    }

    private static Map<UnarySignature, UnaryResolution> buildUnaryOperators() {
        return Map.of(
                new UnarySignature(UnaryOperator.NEGATE, I32), new UnaryResolution(BoundUnaryOperator.I32_NEGATE, I32),
                new UnarySignature(UnaryOperator.NEGATE, F32), new UnaryResolution(BoundUnaryOperator.F32_NEGATE, F32),
                new UnarySignature(UnaryOperator.NOT, BOOL), new UnaryResolution(BoundUnaryOperator.BOOL_NOT, BOOL),
                new UnarySignature(UnaryOperator.BIT_NOT, I32),
                        new UnaryResolution(BoundUnaryOperator.I32_BIT_NOT, I32));
    }

    record BinarySignature(BinaryOperator operator, Type left, Type right) {}

    record BinaryResolution(BoundBinaryOperator operator, Type resultType) {}

    record UnarySignature(UnaryOperator operator, Type operand) {}

    record UnaryResolution(BoundUnaryOperator operator, Type resultType) {}
}
