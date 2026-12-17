package be.imgn.script.internal.semantics;

import be.imgn.script.TrapKind;
import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.syntax.Pattern;
import be.imgn.script.internal.syntax.SourceSpan;
import org.jspecify.annotations.Nullable;

/// Binds the patterns that compare the matched value with constants (milestone 4 design 4.2, "Literals and ranges"):
/// literals, the numeric constants of `i32`, `i64` and `f32`, ranges and `null`.
///
/// A literal or a range has the type of its constants, which the matched value must have; a string pattern also
/// matches a `string?`. A pattern with an error is reported once and binds as [BoundPattern.Invalid].
final class ValuePatternBinder {

    /// How a type mismatch names the type a `null` pattern matches: any nullable type.
    private static final String NULLABLE_TYPE_NAME = "T?";

    private final BindingContext context;

    ValuePatternBinder(BindingContext context) {
        this.context = context;
    }

    /// Binds `pattern` against a value of type `expected`. The error type accepts every pattern silently.
    BoundPattern bind(Pattern.ValuePattern pattern, Type expected) {
        return switch (pattern) {
            case Pattern.LiteralPattern literal -> bindConstant(literal, expected);
            case Pattern.NumericConstantPattern constant -> bindConstant(constant, expected);
            case Pattern.RangePattern range -> bindRange(range, expected);
            case Pattern.NullPattern nullPattern -> bindNull(nullPattern, expected);
        };
    }

    /// Binds a literal or a numeric constant, `pattern`, against a value of type `expected`.
    private BoundPattern bindConstant(Pattern pattern, Type expected) {
        var value = constantValue(pattern);
        if (value == null) {
            return new BoundPattern.Invalid(pattern.span());
        }
        var type = typeOf(value);
        if (!accepts(expected, type)) {
            reportMismatch(type, expected, pattern.span());
            return new BoundPattern.Invalid(pattern.span());
        }
        return literalOf(value, pattern.span());
    }

    /// Binds a range against a value of type `expected`. Its bounds must have one type that has an order (`i32`,
    /// `i64`, `f32` or `string`: E0202 otherwise, as for the comparison operators), the type of the matched value,
    /// and it must contain a value (E0272).
    private BoundPattern bindRange(Pattern.RangePattern range, Type expected) {
        var low = constantValue(range.low());
        // Once a bound has an error, the other is not looked at: a pattern gets one diagnostic.
        var high = low == null ? null : constantValue(range.high());
        if (low == null || high == null || !hasBoundsOfType(range, low, high, expected)) {
            return new BoundPattern.Invalid(range.span());
        }
        var bound = rangeOf(low, high, range.inclusive(), range.span());
        if (bound == null) {
            context.report(DiagnosticCode.EMPTY_RANGE_PATTERN, range.span());
            return new BoundPattern.Invalid(range.span());
        }
        return bound;
    }

    /// Returns whether the bounds `low` and `high` of `range` have one type with an order, which a value of type
    /// `expected` has, or reports why not (E0202, E0210).
    private boolean hasBoundsOfType(Pattern.RangePattern range, Object low, Object high, Type expected) {
        var type = typeOf(low);
        var highType = typeOf(high);
        if (!type.equals(highType) || type == BuiltinType.BOOL) {
            var operator = range.inclusive() ? "..=" : "..";
            context.report(
                    DiagnosticCode.BINARY_OPERATOR_TYPE_MISMATCH,
                    range.span(),
                    operator,
                    type.displayName(),
                    highType.displayName());
            return false;
        }
        if (!accepts(expected, type)) {
            reportMismatch(type, expected, range.span());
            return false;
        }
        return true;
    }

    /// Binds `null` against a value of type `expected`, which must be nullable.
    private BoundPattern bindNull(Pattern.NullPattern pattern, Type expected) {
        if (expected.isError() || expected instanceof NullableType) {
            return new BoundPattern.Null(pattern.span());
        }
        context.report(DiagnosticCode.TYPE_MISMATCH, pattern.span(), NULLABLE_TYPE_NAME, expected.displayName());
        return new BoundPattern.Invalid(pattern.span());
    }

    /// Returns the value of a literal or a numeric constant: an [Integer], a [Long], a [Float], a [Boolean] or a
    /// [String]. A
    /// numeric constant that does not exist is reported (E0230); for it, and for a pattern left by a syntax error,
    /// which is already reported, returns `null`.
    private @Nullable Object constantValue(Pattern pattern) {
        return switch (pattern) {
            case Pattern.LiteralPattern literal -> literal.value();
            case Pattern.NumericConstantPattern constant -> numericConstantValue(constant);
            default -> null;
        };
    }

    private @Nullable Object numericConstantValue(Pattern.NumericConstantPattern constant) {
        var value = BuiltinTable.constant(constant.typeName(), constant.constantName());
        if (value == null) {
            context.report(
                    DiagnosticCode.MEMBER_NOT_FOUND, constant.span(), constant.typeName(), constant.constantName());
            return null;
        }
        if (!constant.negated()) {
            return value;
        }
        return switch (value) {
            case Integer integer
            when integer == Integer.MIN_VALUE -> {
                // As in expressions, where the negation traps.
                context.report(DiagnosticCode.CONSTANT_TRAPS, constant.span(), TrapKind.INTEGER_OVERFLOW.description());
                yield null;
            }
            case Integer integer -> -integer;
            case Long integer
            when integer == Long.MIN_VALUE -> {
                // As in expressions, where the negation traps.
                context.report(DiagnosticCode.CONSTANT_TRAPS, constant.span(), TrapKind.INTEGER_OVERFLOW.description());
                yield null;
            }
            case Long integer -> -integer;
            default -> -(Float) value;
        };
    }

    /// Returns the range from `low` to `high`, constants of one type with an order, or `null` if it contains no
    /// value: its low bound is above its high bound, or equal to it when the high bound is excluded, or a bound is
    /// NaN.
    private static @Nullable BoundPattern rangeOf(Object low, Object high, boolean inclusive, SourceSpan span) {
        return switch (low) {
            case Integer lowInt -> intRangeOf(lowInt, (Integer) high, inclusive, span);
            case Long lowLong -> longRangeOf(lowLong, (Long) high, inclusive, span);
            case Float lowFloat -> floatRangeOf(lowFloat, (Float) high, inclusive, span);
            default -> stringRangeOf((String) low, (String) high, inclusive, span);
        };
    }

    private static @Nullable BoundPattern intRangeOf(int low, int high, boolean inclusive, SourceSpan span) {
        // In `long`, so that `i32.min` as an excluded high bound gives an empty range rather than wrapping.
        var highIncluded = inclusive ? (long) high : (long) high - 1;
        return low > highIncluded ? null : new BoundPattern.IntRange(low, (int) highIncluded, span);
    }

    private static @Nullable BoundPattern longRangeOf(long low, long high, boolean inclusive, SourceSpan span) {
        if (!inclusive && high == Long.MIN_VALUE) {
            return null;
        }
        var highIncluded = inclusive ? high : high - 1;
        return low > highIncluded ? null : new BoundPattern.LongRange(low, highIncluded, span);
    }

    private static @Nullable BoundPattern floatRangeOf(float low, float high, boolean inclusive, SourceSpan span) {
        var empty = Float.isNaN(low) || Float.isNaN(high) || (inclusive ? low > high : low >= high);
        return empty ? null : new BoundPattern.FloatRange(low, high, inclusive, span);
    }

    private static @Nullable BoundPattern stringRangeOf(String low, String high, boolean inclusive, SourceSpan span) {
        var order = low.compareTo(high);
        var empty = inclusive ? order > 0 : order >= 0;
        return empty ? null : new BoundPattern.StringRange(low, high, inclusive, span);
    }

    private static BoundPattern literalOf(Object value, SourceSpan span) {
        return switch (value) {
            case Integer integer -> new BoundPattern.IntLiteral(integer, span);
            case Long integer -> new BoundPattern.LongLiteral(integer, span);
            case Float floatingPoint -> new BoundPattern.FloatLiteral(floatingPoint, span);
            case Boolean bool -> new BoundPattern.BoolLiteral(bool, span);
            default -> new BoundPattern.StringLiteral((String) value, span);
        };
    }

    private static Type typeOf(Object value) {
        return switch (value) {
            case Integer _ -> BuiltinType.I32;
            case Long _ -> BuiltinType.I64;
            case Float _ -> BuiltinType.F32;
            case Boolean _ -> BuiltinType.BOOL;
            default -> BuiltinType.STRING;
        };
    }

    /// Returns whether a value of type `expected` can be compared with constants of type `type`: the same type, or
    /// a `string?` for strings. The error type accepts every pattern.
    private static boolean accepts(Type expected, Type type) {
        return expected.isError()
                || expected.equals(type)
                || (type == BuiltinType.STRING && expected.equals(new NullableType(BuiltinType.STRING)));
    }

    /// Reports a pattern of type `type` on a value of type `expected` (E0210, the pattern's type first).
    private void reportMismatch(Type type, Type expected, SourceSpan span) {
        context.report(DiagnosticCode.TYPE_MISMATCH, span, type.displayName(), expected.displayName());
    }
}
