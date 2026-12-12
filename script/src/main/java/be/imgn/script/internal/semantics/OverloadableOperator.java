package be.imgn.script.internal.semantics;

import be.imgn.script.internal.syntax.BinaryOperator;
import be.imgn.script.internal.syntax.TokenKind;
import org.jspecify.annotations.Nullable;

/// The operators a struct or sum type may define (milestone 4 design 5), and how their functions are named: an
/// operator of a type `T` is the function `operator$name$k` of `T`, compiled to the static method
/// `T$operator$name$k` (design 7.10), `k` its index among the type's operator definitions, since two definitions of
/// one operator may have the same JVM descriptor once their parameters are scalarised. Diagnostics and stack traces
/// show it as `T.operator *`.
public enum OverloadableOperator {
    ADD("+", "add", 2),
    SUBTRACT("-", "subtract", 2),
    MULTIPLY("*", "multiply", 2),
    DIVIDE("/", "divide", 2),
    REMAINDER("%", "remainder", 2),
    NEGATE("-", "negate", 1),
    LESS("<", "less", 2);

    /// What the name of an operator's function starts with; script names never contain `$`.
    private static final String FUNCTION_PREFIX = "operator$";

    /// What separates the parts of an operator's function name.
    private static final char SEPARATOR = '$';

    private final String symbol;
    private final String functionPart;
    private final int parameterCount;

    OverloadableOperator(String symbol, String functionPart, int parameterCount) {
        this.symbol = symbol;
        this.functionPart = functionPart;
        this.parameterCount = parameterCount;
    }

    /// Returns the operator as written: `+`.
    public String symbol() {
        return symbol;
    }

    /// Returns how many parameters a definition takes.
    public int parameterCount() {
        return parameterCount;
    }

    /// Returns the name of the function of the definition at `index` among its type's operator definitions:
    /// `operator$add$0`.
    public String functionName(int index) {
        return FUNCTION_PREFIX + functionPart + SEPARATOR + index;
    }

    /// Returns whether `functionName`, the name of a function of a type, is an operator's: `operator$add$0`.
    public static boolean isOperatorFunction(String functionName) {
        return functionName.startsWith(FUNCTION_PREFIX);
    }

    /// Returns the operator a definition of `token` with `parameterCount` parameters defines: unary `-` with one
    /// parameter, binary `-` otherwise.
    public static OverloadableOperator declaredAs(TokenKind token, int parameterCount) {
        return switch (token) {
            case PLUS -> ADD;
            case MINUS -> parameterCount == 1 ? NEGATE : SUBTRACT;
            case STAR -> MULTIPLY;
            case SLASH -> DIVIDE;
            case PERCENT -> REMAINDER;
            case LESS -> LESS;
            default -> throw new IllegalArgumentException("not an operator a type can define: " + token);
        };
    }

    /// Returns the operator whose definitions `operator` calls, or `null` if a type cannot define it: the comparisons
    /// `>`, `<=` and `>=` call `<` (design 5).
    public static @Nullable OverloadableOperator calledBy(BinaryOperator operator) {
        return switch (operator) {
            case ADD -> ADD;
            case SUBTRACT -> SUBTRACT;
            case MULTIPLY -> MULTIPLY;
            case DIVIDE -> DIVIDE;
            case REMAINDER -> REMAINDER;
            case LESS, GREATER, LESS_OR_EQUAL, GREATER_OR_EQUAL -> LESS;
            default -> null;
        };
    }

    /// Returns how diagnostics and stack traces name the function `functionName` of a type: `operator *` for an
    /// operator's function `operator$multiply$0`, the name itself for a method.
    public static String displayNameOf(String functionName) {
        if (!functionName.startsWith(FUNCTION_PREFIX)) {
            return functionName;
        }
        var partEnd = functionName.indexOf(SEPARATOR, FUNCTION_PREFIX.length());
        var part = functionName.substring(FUNCTION_PREFIX.length(), partEnd < 0 ? functionName.length() : partEnd);
        for (var operator : values()) {
            if (operator.functionPart.equals(part)) {
                return "operator " + operator.symbol;
            }
        }
        return functionName;
    }
}
