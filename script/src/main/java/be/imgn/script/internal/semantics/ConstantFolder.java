package be.imgn.script.internal.semantics;

import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.layout.ScalarKind;
import be.imgn.script.internal.runtime.support.LongArithmetic;
import be.imgn.script.internal.runtime.support.TextForms;
import be.imgn.script.internal.syntax.ModifiedUtf8;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// Folds constant expressions of the bound tree to their values (design 3.2), with exactly the run-time
/// semantics: `i32` and `i64` arithmetic that fails where it would trap, IEEE `f32` arithmetic in Java `float`, and
/// short-circuit `&&` and `||`, whose right operand is checked for constness but not evaluated when the left one
/// decides.
///
/// A constant expression is made of literals (a use of a constant is bound as the literal of its value) and
/// operators; from milestone 4 (design 1.8), also of constructions of structs whose values are constant
/// expressions or `null` (for a nullable field), of variants of sum types whose values are constant
/// expressions, and of field reads of constant structs; from milestone 6 (design 1.2 rule 5), also of named
/// functions of the module, whose value is their [BoundExpression.FunctionConstant]. A struct or sum type value
/// folds into a [BoundExpression.CompoundConstant], one value per scalar. Operators, methods and `==` on
/// structs and sum types are not constant.
///
/// All string work, and every scalar of a struct value it builds or copies, is charged to one [FoldingBudget]
/// per compilation, shared by every fold.
final class ConstantFolder {

    /// The scalar types a constant can have, and so a field read used as a value on its own.
    private static final Set<Type> SCALAR_CONSTANT_TYPES =
            Set.of(BuiltinType.I32, BuiltinType.I64, BuiltinType.F32, BuiltinType.BOOL, BuiltinType.STRING);

    private final FoldingBudget budget = new FoldingBudget();

    /// The layouts of the struct types whose values it folds.
    private final Layouts layouts;

    /// The modified UTF-8 length of each string the folder has seen, so that measuring a string costs its length
    /// once: strings are values of literals and of folded constants, and each use of a constant shares its string.
    private final IdentityHashMap<String, Long> lengths = new IdentityHashMap<>();

    private int operations;

    /// Creates a folder with layouts of its own.
    ConstantFolder() {
        this(new Layouts());
    }

    /// Creates a folder that finds the scalars of struct values in `layouts`.
    ConstantFolder(Layouts layouts) {
        this.layouts = layouts;
    }

    /// Folds `expression`: returns its value, or why it has none.
    Result fold(BoundExpression expression) {
        try {
            return new Value(evaluate(expression));
        } catch (FoldingFailure failure) {
            return failure.failure;
        }
    }

    FoldingBudget budget() {
        return budget;
    }

    /// Returns how many nodes have been evaluated or checked; tests use it to check that each constant is folded once.
    int operations() {
        return operations;
    }

    /// Returns the node of a folded value, for a use of a constant at `span`: a literal, a struct value, an
    /// empty collection, or a named function.
    static BoundExpression expressionOf(Object value, SourceSpan span) {
        return switch (value) {
            case BoundExpression.CompoundConstant compound -> compound.at(span);
            case BoundExpression.EmptyCollection empty -> empty.at(span);
            case BoundExpression.FunctionConstant function -> function.at(span);
            default -> literalOf(value, span);
        };
    }

    /// Returns the literal node of a folded scalar value, for a use of a constant at `span`.
    static BoundExpression.Literal literalOf(Object value, SourceSpan span) {
        return switch (value) {
            case Integer integer -> new BoundExpression.IntegerLiteral(integer, span);
            case Long integer -> new BoundExpression.LongLiteral(integer, span);
            case Float floatingPoint -> new BoundExpression.FloatLiteral(floatingPoint, span);
            case Boolean bool -> new BoundExpression.BooleanLiteral(bool, span);
            case String string -> new BoundExpression.StringLiteral(string, span);
            default -> throw new IllegalArgumentException("not a constant value: " + value);
        };
    }

    private Object evaluate(BoundExpression expression) {
        operations++;
        return switch (expression) {
            case BoundExpression.Literal literal -> literalValue(literal);
            case BoundExpression.Unary unary -> evaluateUnary(unary);
            case BoundExpression.Binary binary -> evaluateBinary(binary);
            case BoundExpression.Conversion conversion -> evaluateConversion(conversion);
            case BoundExpression.Interpolation interpolation -> evaluateInterpolation(interpolation);
            case BoundExpression.Compound compound -> evaluateCompound(compound);
            case BoundExpression.EmptyCollection _ -> expression;
            case BoundExpression.ListLiteral _, BoundExpression.MapLiteral _, BoundExpression.FilledCollection _ ->
                throw new FoldingFailure(Reason.COLLECTION_LITERAL, expression.span(), 0);
            default -> throw new FoldingFailure(Reason.NOT_CONSTANT, expression.span(), 0);
        };
    }

    /// Returns the value of `literal`: its scalar, or the function constant itself; `null` is never constant.
    private static Object literalValue(BoundExpression.Literal literal) {
        return switch (literal) {
            case BoundExpression.IntegerLiteral integer -> integer.value();
            case BoundExpression.LongLiteral integer -> integer.value();
            case BoundExpression.FloatLiteral floatingPoint -> floatingPoint.value();
            case BoundExpression.BooleanLiteral bool -> bool.value();
            case BoundExpression.StringLiteral string -> string.value();
            case BoundExpression.FunctionConstant constant -> constant;
            case BoundExpression.NullLiteral _ -> throw new FoldingFailure(Reason.NOT_CONSTANT, literal.span(), 0);
        };
    }

    /// Checks that `expression` is a constant expression without evaluating it.
    private void requireConstant(BoundExpression expression) {
        operations++;
        switch (expression) {
            case BoundExpression.Literal _ -> {
                // A literal is constant.
            }
            case BoundExpression.Unary unary -> requireConstant(unary.operand());
            case BoundExpression.Conversion conversion -> requireConstant(conversion.operand());
            case BoundExpression.Interpolation interpolation -> {
                for (var part : interpolation.parts()) {
                    requireConstant(part);
                }
            }
            case BoundExpression.Binary binary -> {
                requireConstant(binary.left());
                requireConstant(binary.right());
            }
            case BoundExpression.Compound compound -> requireConstantCompound(compound);
            case BoundExpression.EmptyCollection _ -> {
                // The empty literal is constant: it never allocates.
            }
            case BoundExpression.ListLiteral _, BoundExpression.MapLiteral _, BoundExpression.FilledCollection _ ->
                throw new FoldingFailure(Reason.COLLECTION_LITERAL, expression.span(), 0);
            default -> throw new FoldingFailure(Reason.NOT_CONSTANT, expression.span(), 0);
        }
    }

    /// Checks that a struct value is a constant expression without evaluating it: a constant, a construction whose
    /// values are constant or `null`, or a field read of a constant struct.
    private void requireConstantCompound(BoundExpression.Compound compound) {
        switch (compound) {
            case BoundExpression.CompoundConstant _ -> {
                // A folded value is constant.
            }
            case BoundExpression.StructConstruction construction -> {
                for (var value : construction.values()) {
                    requireConstantFieldValue(value.value());
                }
            }
            case BoundExpression.VariantConstruction construction -> {
                for (var value : construction.values()) {
                    requireConstantFieldValue(value.value());
                }
            }
            case BoundExpression.FieldRead read -> {
                requireConstant(read.target());
                if (!Layouts.isCompound(read.type()) && !isScalarConstantType(read.type())) {
                    throw new FoldingFailure(Reason.NOT_CONSTANT, read.span(), 0);
                }
            }
            case BoundExpression.CompoundEquality equality ->
                throw new FoldingFailure(Reason.NOT_CONSTANT, equality.span(), 0);
            case BoundExpression.VectorOperation operation ->
                throw new FoldingFailure(Reason.NOT_CONSTANT, operation.span(), 0);
        }
    }

    /// Checks that the value of a field in a construction is constant: `null`, a field of a constant struct, or a
    /// constant expression.
    private void requireConstantFieldValue(BoundExpression value) {
        switch (value) {
            case BoundExpression.NullLiteral _ -> {
                // `null` is constant as the value of a nullable field (design 1.8).
            }
            case BoundExpression.FieldRead read -> requireConstant(read.target());
            default -> requireConstant(value);
        }
    }

    /// Folds a struct value or a field read (design 1.8). An equality of compound values and an operation of the
    /// built-in structs are not constant: they are the work of a function, as operators and methods on structs are.
    private Object evaluateCompound(BoundExpression.Compound compound) {
        return switch (compound) {
            case BoundExpression.CompoundConstant constant -> constant;
            case BoundExpression.StructConstruction construction -> evaluateConstruction(construction);
            case BoundExpression.VariantConstruction construction -> evaluateVariant(construction);
            case BoundExpression.FieldRead read -> evaluateFieldRead(read);
            case BoundExpression.CompoundEquality equality ->
                throw new FoldingFailure(Reason.NOT_CONSTANT, equality.span(), 0);
            case BoundExpression.VectorOperation operation ->
                throw new FoldingFailure(Reason.NOT_CONSTANT, operation.span(), 0);
        };
    }

    /// Folds an expression of a compound type into its value.
    private BoundExpression.CompoundConstant evaluateStructValue(BoundExpression value) {
        if (evaluate(value) instanceof BoundExpression.CompoundConstant constant) {
            return constant;
        }
        throw new FoldingFailure(Reason.NOT_CONSTANT, value.span(), 0);
    }

    /// Folds a construction: the values in written order, each placed at its field's scalars, charged to the budget
    /// one unit per scalar of the struct.
    private BoundExpression.CompoundConstant evaluateConstruction(BoundExpression.StructConstruction construction) {
        var type = construction.type();
        var scalars = new ArrayList<@Nullable Object>(Collections.nCopies(scalarCount(type), null));
        for (var value : construction.values()) {
            var field = value.field();
            var offset = fieldOffset(type, field);
            var fieldScalars = scalarsOf(value.value(), field.type());
            for (var index = 0; index < fieldScalars.size(); index++) {
                scalars.set(offset + index, fieldScalars.get(index));
            }
        }
        chargeScalars(scalars.size(), construction.span());
        return new BoundExpression.CompoundConstant(type, scalars, construction.span());
    }

    /// Folds a variant of a sum type (design 1.8): its tag, then the values in written order, each placed at its
    /// field's slots, and the neutral value of their kind (`0`, `0.0f`, `0L` or `null`) in the slots the variant
    /// does not use (design 7.1), charged to the budget one unit per scalar of the sum type.
    private BoundExpression.CompoundConstant evaluateVariant(BoundExpression.VariantConstruction construction) {
        var type = construction.type();
        var scalars = new ArrayList<@Nullable Object>();
        for (var scalar : layouts.layoutOf(type).scalars()) {
            scalars.add(neutralValueOf(scalar.kind()));
        }
        scalars.set(0, construction.tag());
        for (var value : construction.values()) {
            var slots = layouts.fieldSlots(type, construction.tag(), construction.fieldIndexOf(value.field()));
            var fieldScalars = scalarsOf(value.value(), value.field().type());
            for (var index = 0; index < fieldScalars.size(); index++) {
                scalars.set(slots.get(index), fieldScalars.get(index));
            }
        }
        chargeScalars(scalars.size(), construction.span());
        return new BoundExpression.CompoundConstant(type, scalars, construction.span());
    }

    /// Returns the value a slot of kind `kind` holds when its variant does not use it (design 7.1).
    private static @Nullable Object neutralValueOf(ScalarKind kind) {
        return switch (kind) {
            case INT -> 0;
            case FLOAT -> 0.0f;
            case LONG -> 0L;
            case REFERENCE -> null;
        };
    }

    /// Returns the scalars of `value`, the value of a field of type `type` in a construction: `null` for the `null`
    /// literal, a slice of a constant struct for a field read, whatever the field's type, and otherwise the folded
    /// value's.
    private List<@Nullable Object> scalarsOf(BoundExpression value, Type type) {
        if (value instanceof BoundExpression.NullLiteral) {
            return Collections.singletonList(null);
        }
        if (value instanceof BoundExpression.FieldRead read) {
            return fieldScalars(read);
        }
        if (Layouts.isCompound(type)) {
            return evaluateStructValue(value).scalars();
        }
        return List.of(evaluate(value));
    }

    /// Folds `target.field` used as a value: a struct value, or a scalar of one of the types a constant can have. A
    /// field of another type, such as `string?`, is not constant on its own; it is only copied into a construction.
    private Object evaluateFieldRead(BoundExpression.FieldRead read) {
        var scalars = fieldScalars(read);
        if (Layouts.isCompound(read.type())) {
            return new BoundExpression.CompoundConstant(read.type(), scalars, read.span());
        }
        var value = scalars.getFirst();
        if (value == null || !isScalarConstantType(read.type())) {
            throw new FoldingFailure(Reason.NOT_CONSTANT, read.span(), 0);
        }
        return value;
    }

    /// Returns whether a constant can have the scalar type `type`: `i32`, `i64`, `f32`, `bool`, `string`, or a
    /// function type (milestone 6 design 1.2 rule 5), whose value is a named function of the module.
    private static boolean isScalarConstantType(Type type) {
        return SCALAR_CONSTANT_TYPES.contains(type) || type instanceof FunctionType;
    }

    /// Returns the scalars of the field `read` reads from a constant struct, charged to the budget one unit each.
    private List<@Nullable Object> fieldScalars(BoundExpression.FieldRead read) {
        var target = evaluateStructValue(read.target());
        var offset = fieldOffset(target.type(), read.field());
        var count = scalarCount(read.field().type());
        chargeScalars(count, read.span());
        return target.scalars().subList(offset, offset + count);
    }

    /// Returns the index of the first scalar of `field` in the layout of `type`, the struct that declares it.
    private int fieldOffset(Type type, FieldSymbol field) {
        if (!(type instanceof StructType struct)) {
            throw new IllegalArgumentException("not a struct type: " + type.displayName());
        }
        var offset = 0;
        for (var candidate : struct.symbol().fields()) {
            if (candidate == field) {
                return offset;
            }
            offset += scalarCount(candidate.type());
        }
        throw new IllegalArgumentException("'" + field.name() + "' is not a field of " + type.displayName());
    }

    private int scalarCount(Type type) {
        return layouts.layoutOf(type).scalarCount();
    }

    private void chargeScalars(int count, SourceSpan span) {
        if (!budget.charge(count)) {
            throw new FoldingFailure(Reason.BUDGET_EXHAUSTED, span, 0);
        }
    }

    private Object evaluateUnary(BoundExpression.Unary unary) {
        var operand = evaluate(unary.operand());
        return switch (unary.operator()) {
            case I32_NEGATE -> {
                var value = (int) operand;
                if (value == Integer.MIN_VALUE) {
                    throw new FoldingFailure(Reason.INTEGER_OVERFLOW, unary.span(), 0);
                }
                yield -value;
            }
            case I64_NEGATE -> {
                var value = (long) operand;
                if (value == Long.MIN_VALUE) {
                    throw new FoldingFailure(Reason.INTEGER_OVERFLOW, unary.span(), 0);
                }
                yield -value;
            }
            case F32_NEGATE -> -(float) operand;
            case BOOL_NOT -> !(boolean) operand;
            case I32_BIT_NOT -> ~(int) operand;
        };
    }

    /// Converts with the run-time semantics: `i2f`, `f2i`, `i2l`, `l2f` are Java's casts, the conversions of an
    /// `i64` to `i32` and of an `f32` to `i64` fail where they would trap, and `string(...)` is the text form,
    /// charged to the budget like any string the folder builds.
    private Object evaluateConversion(BoundExpression.Conversion conversion) {
        var operand = evaluate(conversion.operand());
        return switch (conversion.target()) {
            case I32 -> toI32(conversion, operand);
            case I64 -> toI64(conversion, operand);
            case F32 -> toF32(operand);
            case STRING -> textForm(conversion, operand);
            default -> throw new IllegalStateException("not a conversion target: " + conversion.target());
        };
    }

    /// Builds the text of a constant interpolation, charged to the budget by its length like a concatenation.
    private String evaluateInterpolation(BoundExpression.Interpolation interpolation) {
        var text = new StringBuilder(interpolation.pieces().getFirst());
        for (var index = 0; index < interpolation.parts().size(); index++) {
            text.append(textOf(evaluate(interpolation.parts().get(index))));
            text.append(interpolation.pieces().get(index + 1));
        }
        var result = text.toString();
        var length = lengthOf(result);
        if (length > ModifiedUtf8.MAXIMUM_CONSTANT_BYTES) {
            throw new FoldingFailure(Reason.TOO_LONG, interpolation.span(), length);
        }
        if (!budget.charge(length)) {
            throw new FoldingFailure(Reason.BUDGET_EXHAUSTED, interpolation.span(), 0);
        }
        return result;
    }

    private String textForm(BoundExpression.Conversion conversion, Object operand) {
        var text = textOf(operand);
        var length = lengthOf(text);
        if (!budget.charge(length)) {
            throw new FoldingFailure(Reason.BUDGET_EXHAUSTED, conversion.span(), 0);
        }
        return text;
    }

    /// Returns the text form of a value, as `string(...)` and interpolation give it at run time.
    private static Object toI32(BoundExpression.Conversion conversion, Object operand) {
        return switch (operand) {
            case Float value -> (int) (float) value;
            case Long value when LongArithmetic.fitsI32(value) -> (int) (long) value;
            case Long _ -> throw new FoldingFailure(Reason.CONVERSION_OUT_OF_RANGE, conversion.span(), 0);
            default -> operand;
        };
    }

    private static Object toI64(BoundExpression.Conversion conversion, Object operand) {
        return switch (operand) {
            case Integer value -> (long) value;
            case Float value when LongArithmetic.fitsI64(value) -> (long) (float) value;
            case Float _ -> throw new FoldingFailure(Reason.CONVERSION_OUT_OF_RANGE, conversion.span(), 0);
            default -> operand;
        };
    }

    private static Object toF32(Object operand) {
        return switch (operand) {
            case Integer value -> (float) value;
            case Long value -> (float) value;
            default -> operand;
        };
    }

    private static String textOf(Object value) {
        return switch (value) {
            case Integer integer -> TextForms.of(integer);
            case Long integer -> TextForms.of(integer);
            case Float floatingPoint -> TextForms.of(floatingPoint);
            case Boolean bool -> TextForms.of(bool);
            default -> (String) value;
        };
    }

    private Object evaluateBinary(BoundExpression.Binary binary) {
        return switch (binary.operator()) {
            case BOOL_AND, BOOL_OR -> evaluateLogical(binary);
            default -> evaluateBothOperands(binary);
        };
    }

    /// Folds an operator that evaluates both operands, left first.
    private Object evaluateBothOperands(BoundExpression.Binary binary) {
        var operator = binary.operator();
        var left = evaluate(binary.left());
        var right = evaluate(binary.right());
        return switch (operator) {
            case I32_ADD, I32_SUBTRACT, I32_MULTIPLY, I32_DIVIDE, I32_REMAINDER ->
                integerArithmetic(binary, (int) left, (int) right);
            case I32_BIT_AND, I32_BIT_OR, I32_BIT_XOR, I32_SHIFT_LEFT, I32_SHIFT_RIGHT, I32_SHIFT_RIGHT_UNSIGNED ->
                integerBitwise(operator, (int) left, (int) right);
            case F32_ADD, F32_SUBTRACT, F32_MULTIPLY, F32_DIVIDE, F32_REMAINDER ->
                floatArithmetic(operator, (float) left, (float) right);
            case I32_LESS, I32_LESS_OR_EQUAL, I32_GREATER, I32_GREATER_OR_EQUAL, I32_EQUAL, I32_NOT_EQUAL ->
                integerComparison(operator, (int) left, (int) right);
            case I64_ADD,
                    I64_SUBTRACT,
                    I64_MULTIPLY,
                    I64_DIVIDE,
                    I64_REMAINDER,
                    I64_LESS,
                    I64_LESS_OR_EQUAL,
                    I64_GREATER,
                    I64_GREATER_OR_EQUAL,
                    I64_EQUAL,
                    I64_NOT_EQUAL -> longOperation(binary, (long) left, (long) right);
            case F32_LESS, F32_LESS_OR_EQUAL, F32_GREATER, F32_GREATER_OR_EQUAL, F32_EQUAL, F32_NOT_EQUAL ->
                floatComparison(operator, (float) left, (float) right);
            case BOOL_EQUAL, BOOL_NOT_EQUAL ->
                ((boolean) left == (boolean) right) == (operator == BoundBinaryOperator.BOOL_EQUAL);
            case STRING_EQUAL, STRING_NOT_EQUAL -> stringEquality(binary, (String) left, (String) right);
            case STRING_LESS, STRING_LESS_OR_EQUAL, STRING_GREATER, STRING_GREATER_OR_EQUAL ->
                stringOrdering(binary, (String) left, (String) right);
            case STRING_CONCATENATE -> concatenate(binary, (String) left, (String) right);
            // `&&` and `||` are folded by evaluateLogical; `null` and the values of Java and nullable types are never
            // constant, so an operand of a reference equality has failed already. Only lowering produces the eager `&`.
            case BOOL_AND,
                    BOOL_OR,
                    BOOL_EAGER_AND,
                    REFERENCE_EQUAL,
                    REFERENCE_NOT_EQUAL,
                    NULLABLE_STRING_EQUAL,
                    NULLABLE_STRING_NOT_EQUAL ->
                throw new IllegalStateException("not folded with both operands evaluated: " + operator);
        };
    }

    /// `&&` and `||`: when the left operand decides, the right one is only checked for constness.
    private boolean evaluateLogical(BoundExpression.Binary binary) {
        var left = (boolean) evaluate(binary.left());
        var leftDecides = binary.operator() == BoundBinaryOperator.BOOL_AND ? !left : left;
        if (leftDecides) {
            requireConstant(binary.right());
            return left;
        }
        return (boolean) evaluate(binary.right());
    }

    /// Folds an `i32` operator, failing where the run time traps: on a zero divisor, and on an exact result that does
    /// not fit, which it computes in `long`, where none of these operations overflows.
    private static int integerArithmetic(BoundExpression.Binary binary, int left, int right) {
        var operator = binary.operator();
        var dividing = operator == BoundBinaryOperator.I32_DIVIDE || operator == BoundBinaryOperator.I32_REMAINDER;
        if (dividing && right == 0) {
            throw new FoldingFailure(Reason.DIVISION_BY_ZERO, binary.operatorSpan(), 0);
        }
        var exact = switch (operator) {
            case I32_ADD -> (long) left + right;
            case I32_SUBTRACT -> (long) left - right;
            case I32_MULTIPLY -> (long) left * right;
            case I32_DIVIDE -> (long) left / right;
            default -> (long) left % right;
        };
        if (!LongArithmetic.fitsI32(exact)) {
            throw new FoldingFailure(Reason.INTEGER_OVERFLOW, binary.span(), 0);
        }
        return (int) exact;
    }

    /// Folds an `i64` arithmetic operator or comparison.
    private static Object longOperation(BoundExpression.Binary binary, long left, long right) {
        return switch (binary.operator()) {
            case I64_ADD, I64_SUBTRACT, I64_MULTIPLY, I64_DIVIDE, I64_REMAINDER -> longArithmetic(binary, left, right);
            default -> longComparison(binary.operator(), left, right);
        };
    }

    /// Folds an `i64` operator, failing where the run time traps: on a zero divisor, and on an exact result that does
    /// not fit, decided as [LongArithmetic] decides it.
    private static long longArithmetic(BoundExpression.Binary binary, long left, long right) {
        var operator = binary.operator();
        var dividing = operator == BoundBinaryOperator.I64_DIVIDE || operator == BoundBinaryOperator.I64_REMAINDER;
        if (dividing && right == 0) {
            throw new FoldingFailure(Reason.DIVISION_BY_ZERO, binary.operatorSpan(), 0);
        }
        if (longOverflows(operator, left, right)) {
            throw new FoldingFailure(Reason.INTEGER_OVERFLOW, binary.span(), 0);
        }
        return switch (operator) {
            case I64_ADD -> left + right;
            case I64_SUBTRACT -> left - right;
            case I64_MULTIPLY -> left * right;
            case I64_DIVIDE -> left / right;
            default -> left % right;
        };
    }

    /// Returns whether the exact result of the `i64` `operator` on `left` and `right` does not fit in an `i64`.
    private static boolean longOverflows(BoundBinaryOperator operator, long left, long right) {
        return switch (operator) {
            case I64_ADD -> LongArithmetic.additionOverflows(left, right, left + right);
            case I64_SUBTRACT -> LongArithmetic.subtractionOverflows(left, right, left - right);
            case I64_MULTIPLY -> LongArithmetic.multiplicationOverflows(Math.multiplyHigh(left, right), left * right);
            case I64_DIVIDE -> left == Long.MIN_VALUE && right == -1;
            default -> false;
        };
    }

    /// The JVM's shifts use only the low five bits of the count, as Java's do.
    private static int integerBitwise(BoundBinaryOperator operator, int left, int right) {
        return switch (operator) {
            case I32_BIT_AND -> left & right;
            case I32_BIT_OR -> left | right;
            case I32_BIT_XOR -> left ^ right;
            case I32_SHIFT_LEFT -> left << right;
            case I32_SHIFT_RIGHT -> left >> right;
            default -> left >>> right;
        };
    }

    private static float floatArithmetic(BoundBinaryOperator operator, float left, float right) {
        return switch (operator) {
            case F32_ADD -> left + right;
            case F32_SUBTRACT -> left - right;
            case F32_MULTIPLY -> left * right;
            case F32_DIVIDE -> left / right;
            default -> left % right;
        };
    }

    private static boolean integerComparison(BoundBinaryOperator operator, int left, int right) {
        return switch (operator) {
            case I32_LESS -> left < right;
            case I32_LESS_OR_EQUAL -> left <= right;
            case I32_GREATER -> left > right;
            case I32_GREATER_OR_EQUAL -> left >= right;
            case I32_EQUAL -> left == right;
            default -> left != right;
        };
    }

    private static boolean longComparison(BoundBinaryOperator operator, long left, long right) {
        return switch (operator) {
            case I64_LESS -> left < right;
            case I64_LESS_OR_EQUAL -> left <= right;
            case I64_GREATER -> left > right;
            case I64_GREATER_OR_EQUAL -> left >= right;
            case I64_EQUAL -> left == right;
            default -> left != right;
        };
    }

    /// Compares with the JVM's `fcmpl`/`fcmpg` semantics, as the generated code does: any comparison with NaN is false
    /// except `!=`, and `-0.0` equals `0.0`.
    private static boolean floatComparison(BoundBinaryOperator operator, float left, float right) {
        return switch (operator) {
            case F32_LESS -> left < right;
            case F32_LESS_OR_EQUAL -> left <= right;
            case F32_GREATER -> left > right;
            case F32_GREATER_OR_EQUAL -> left >= right;
            case F32_EQUAL -> left == right;
            default -> left != right;
        };
    }

    private boolean stringEquality(BoundExpression.Binary binary, String left, String right) {
        charge(binary, lengthOf(left) + lengthOf(right));
        var equal = left.equals(right);
        return binary.operator() == BoundBinaryOperator.STRING_EQUAL ? equal : !equal;
    }

    /// Orders strings by UTF-16 code unit, as `String.compareTo` does at run time; charged like an equality.
    private boolean stringOrdering(BoundExpression.Binary binary, String left, String right) {
        charge(binary, lengthOf(left) + lengthOf(right));
        var order = left.compareTo(right);
        return switch (binary.operator()) {
            case STRING_LESS -> order < 0;
            case STRING_LESS_OR_EQUAL -> order <= 0;
            case STRING_GREATER -> order > 0;
            default -> order >= 0;
        };
    }

    private String concatenate(BoundExpression.Binary binary, String left, String right) {
        var length = lengthOf(left) + lengthOf(right);
        if (length > ModifiedUtf8.MAXIMUM_CONSTANT_BYTES) {
            throw new FoldingFailure(Reason.TOO_LONG, binary.span(), length);
        }
        charge(binary, length);
        var result = left.concat(right);
        lengths.put(result, length);
        return result;
    }

    private void charge(BoundExpression.Binary binary, long bytes) {
        if (!budget.charge(bytes)) {
            throw new FoldingFailure(Reason.BUDGET_EXHAUSTED, binary.span(), 0);
        }
    }

    private long lengthOf(String string) {
        return lengths.computeIfAbsent(string, ModifiedUtf8::length);
    }

    /// Why an expression has no constant value.
    enum Reason {
        /// It is not a constant expression.
        NOT_CONSTANT,
        /// It holds a collection literal with elements, or `filled`, which allocate (milestone 5 design 1.2).
        COLLECTION_LITERAL,
        /// It divides an `i32` or an `i64` by zero.
        DIVISION_BY_ZERO,
        /// Its `i32` or `i64` arithmetic overflows, which traps at run time.
        INTEGER_OVERFLOW,
        /// It converts a value to an integer type that cannot hold it, which traps at run time.
        CONVERSION_OUT_OF_RANGE,
        /// It builds a string too long for a class-file constant.
        TOO_LONG,
        /// Its string work exceeds the folding budget.
        BUDGET_EXHAUSTED
    }

    /// The result of folding an expression.
    sealed interface Result permits Value, Failure {}

    /// A folded value: an `Integer`, `Long`, `Float`, `Boolean` or `String`, a [BoundExpression.CompoundConstant], or a
    /// [BoundExpression.EmptyCollection].
    record Value(Object value) implements Result {}

    /// A failed fold.
    ///
    /// @param span where the problem is: the operator of a division by zero, otherwise the operation at fault
    /// @param length for [Reason#TOO_LONG], the length of the string in modified UTF-8 bytes; otherwise 0
    record Failure(Reason reason, SourceSpan span, long length) implements Result {}

    /// Ends a fold from any depth; it has no stack trace, since it is not an error of the compiler.
    private static final class FoldingFailure extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final transient Failure failure;

        FoldingFailure(Reason reason, SourceSpan span, long length) {
            super(null, null, false, false);
            this.failure = new Failure(reason, span, length);
        }
    }
}
