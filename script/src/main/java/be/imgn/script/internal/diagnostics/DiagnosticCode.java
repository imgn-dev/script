package be.imgn.script.internal.diagnostics;

import be.imgn.script.Diagnostic.Severity;
import java.util.Locale;

/// Every diagnostic the compiler can report, with its stable code and its message template.
///
/// Templates are [String#format(Locale, String, Object...)] patterns, always formatted with [Locale#ROOT] so that
/// messages do not depend on the host's locale. `docs/DIAGNOSTICS.md` documents each code, and the script test suite
/// has at least one test for each.
public enum DiagnosticCode {
    // Lexical errors: E00xx.
    UNEXPECTED_CHARACTER("E0001", "unexpected character %s"),
    UNTERMINATED_STRING("E0002", "unterminated string literal"),
    UNTERMINATED_BLOCK_COMMENT("E0003", "unterminated block comment"),
    INVALID_ESCAPE("E0004", "invalid escape sequence '\\%s'"),
    INVALID_UNICODE_ESCAPE("E0005", "invalid unicode escape '%s'"),
    INTERPOLATION_NOT_SUPPORTED("E0006", "string interpolation is not supported yet; write '\\${' for a literal '${'"),
    MALFORMED_NUMBER("E0007", "malformed number literal '%s'"),
    INTEGER_LITERAL_TOO_LARGE("E0008", "integer literal '%s' is too large"),
    FLOAT_LITERAL_OUT_OF_RANGE("E0009", "float literal '%s' is out of range"),
    STRING_LITERAL_TOO_LONG("E0010", "string literal is too long: %d bytes, the limit is %d"),

    // Syntax errors: E01xx.
    EXPECTED_EXPRESSION("E0101", "expected an expression, found %s"),
    EXPECTED_TOKEN("E0102", "expected '%s', found %s"),
    CHAINED_COMPARISON("E0103", "comparison operators cannot be chained; use '&&' to combine comparisons"),
    INTEGER_LITERAL_OUT_OF_RANGE("E0104", "integer literal '2147483648' is out of range for 'i32'"),
    EXPRESSION_TOO_DEEP("E0105", "expression is nested too deeply; the limit is %d levels"),

    // Semantic errors: E02xx.
    UNKNOWN_NAME("E0201", "unknown name '%s'"),
    BINARY_OPERATOR_TYPE_MISMATCH("E0202", "operator '%s' cannot be applied to '%s' and '%s'"),
    UNARY_OPERATOR_TYPE_MISMATCH("E0203", "operator '%s' cannot be applied to '%s'"),
    PRINT_ARGUMENT_COUNT("E0204", "'print' expects 1 argument but got %d"),
    UNPRINTABLE_TYPE("E0205", "cannot print a value of type '%s'"),
    UNUSED_EXPRESSION("E0206", "expression result is unused"),
    PRINT_NOT_CALLED("E0207", "'print' is a built-in function and must be called"),
    NOT_CALLABLE("E0208", "a value of type '%s' cannot be called"),
    MODULE_TOO_LARGE("E0209", "module is too large to compile: %s");

    private final String code;
    private final String messageTemplate;

    DiagnosticCode(String code, String messageTemplate) {
        this.code = code;
        this.messageTemplate = messageTemplate;
    }

    public String code() {
        return code;
    }

    /// Returns the severity: codes starting with `E` are errors, codes starting with `W` warnings.
    public Severity severity() {
        return code.startsWith("W") ? Severity.WARNING : Severity.ERROR;
    }

    /// Returns the message for the given template arguments.
    public String message(Object... arguments) {
        return String.format(Locale.ROOT, messageTemplate, arguments);
    }
}
