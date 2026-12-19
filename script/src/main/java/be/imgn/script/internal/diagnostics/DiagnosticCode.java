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
    MALFORMED_NUMBER("E0007", "malformed number literal '%s'"),
    INTEGER_LITERAL_TOO_LARGE("E0008", "integer literal '%s' is too large"),
    FLOAT_LITERAL_OUT_OF_RANGE("E0009", "float literal '%s' is out of range"),
    STRING_TOO_LONG("E0010", "string is too long for a constant: %d bytes, the limit is %d"),
    UNTERMINATED_INTERPOLATION("E0011", "unterminated string interpolation; close it with '}' on the same line"),
    I64_LITERAL_OUT_OF_RANGE("E0012", "integer literal '%s' is out of range for 'i64'"),

    // Syntax errors: E01xx.
    EXPECTED_EXPRESSION("E0101", "expected an expression, found %s"),
    EXPECTED_TOKEN("E0102", "expected %s, found %s"),
    CHAINED_COMPARISON("E0103", "comparison operators cannot be chained; use '&&' to combine comparisons"),
    INTEGER_LITERAL_OUT_OF_RANGE("E0104", "integer literal '2147483648' is out of range for 'i32'"),
    NESTED_TOO_DEEPLY("E0105", "code is nested too deeply; the limit is %d levels"),
    FUNCTION_NOT_AT_TOP_LEVEL("E0106", "functions can only be declared at the top level of a module"),
    ONLY_VARIABLE_ASSIGNABLE("E0107", "only a variable can be assigned"),
    ONLY_DECLARATIONS_EXPORTED(
            "E0108", "only declarations of functions, types, constants and variables can be exported"),
    RANGES_CHAINED("E0109", "ranges cannot be chained"),
    TYPE_NOT_AT_TOP_LEVEL("E0110", "types can only be declared at the top level of a module"),
    EXPECTED_PATTERN("E0111", "expected a pattern, found %s"),
    METHOD_WITHOUT_SELF("E0112", "a method must take 'self' as its first parameter"),
    SELF_MISPLACED("E0113", "'self' can only be the first parameter of a method or a parameter of an operator"),
    TYPE_WITHOUT_MEMBERS("E0114", "'%s' needs at least one %s"),
    CONSTRUCTION_IN_HEAD("E0115", "a construction in the head of 'if', 'while', 'match' or 'for' needs parentheses"),
    LITERAL_FORMS_MIXED("E0116", "a literal cannot mix list elements and map entries"),
    IMPORT_AFTER_OTHER_ITEMS("E0117", "imports must come before every other item of a module"),
    HANDLER_NOT_AT_TOP_LEVEL("E0118", "event handlers can only be declared at the top level of a module"),

    // Semantic errors: E02xx.
    UNKNOWN_NAME("E0201", "unknown name '%s'"),
    BINARY_OPERATOR_TYPE_MISMATCH("E0202", "operator '%s' cannot be applied to '%s' and '%s'"),
    UNARY_OPERATOR_TYPE_MISMATCH("E0203", "operator '%s' cannot be applied to '%s'"),
    ARGUMENT_COUNT("E0204", "'%s' expects %d argument%s but got %d"),
    UNPRINTABLE_TYPE("E0205", "cannot print a value of type '%s'"),
    UNUSED_EXPRESSION("E0206", "expression result is unused"),
    FUNCTION_NOT_CALLED("E0207", "'%s' is a function and must be called; to use it as a value, wrap it in a lambda"),
    NOT_CALLABLE("E0208", "a value of type '%s' cannot be called"),
    MODULE_TOO_LARGE("E0209", "module is too large to compile: %s"),
    TYPE_MISMATCH("E0210", "expected a value of type '%s', found '%s'"),
    BRANCH_TYPES_DIFFER("E0211", "'%s' %s have different types: '%s' and '%s'"),
    IF_WITHOUT_ELSE("E0212", "'if' used as a value needs an 'else' branch"),
    NO_VALUE("E0213", "this expression produces no value"),
    ALREADY_DEFINED("E0214", "'%s' is already defined in this scope"),
    BUILT_IN_NAME_REDEFINED("E0215", "'%s' is a built-in name and cannot be redefined"),
    NOT_ASSIGNABLE("E0216", "cannot %s '%s' because %s"),
    NOT_IN_LOOP("E0217", "'%s' can only be used inside a loop"),
    JUMP_LEAVES_VALUE("E0218", "'%s' cannot leave a block that is used as a value"),
    RETURN_OUTSIDE_FUNCTION("E0219", "'return' can only be used inside a function"),
    RETURN_WITHOUT_VALUE("E0220", "function '%s' returns a value of type '%s', so 'return' needs one"),
    RETURN_WITH_VALUE("E0221", "function '%s' does not return a value, so 'return' cannot have one"),
    MISSING_RETURN("E0222", "function '%s' must return a value of type '%s' on every path"),
    TRAILING_EXPRESSION_INSTEAD_OF_RETURN("E0223", "use 'return' to return a value from a function"),
    USED_BEFORE_DECLARATION("E0225", "'%s' is used before its declaration"),
    NOT_CONSTANT("E0226", "the %s '%s' is not a constant expression%s"),
    RANGE_OUTSIDE_FOR("E0227", "a range can only be used in a 'for' loop"),
    NOT_ITERABLE("E0228", "cannot iterate over a value of type '%s'"),
    UNKNOWN_TYPE("E0229", "unknown type '%s'"),
    MEMBER_NOT_FOUND("E0230", "'%s' has no member '%s'"),
    NOT_A_VALUE("E0231", "'%s' is %s, not a value"),
    INVALID_CONVERSION("E0232", "cannot convert '%s' to '%s'"),
    CONSTANT_DIVISION_BY_ZERO("E0233", "division by zero in a constant expression"),
    TOO_MANY_PARAMETER_SLOTS("E0234", "function '%s' needs %d parameter slots, the limit is %d%s"),
    CONSTANTS_TOO_LARGE("E0235", "constant expressions are too large in total; the limit is %d bytes"),
    TOO_MANY_ERRORS("E0236", "too many errors; stopping after %d"),
    NO_MATCHING_FORM("E0238", "no form of '%s' accepts (%s)"),
    USED_BEFORE_INITIALISATION("E0239", "'%s' is used before its initialiser runs (through the call of '%s')"),
    READ_ONLY_ASSIGNED("E0240", "cannot assign to '%s' because %s"),
    SNIPPET_RESULT_TYPE_MISMATCH("E0241", "the snippet must produce a value of type '%s' but produces '%s'"),
    SNIPPET_WITHOUT_VALUE("E0242", "the snippet must produce a value of type '%s' but produces no value"),
    NULLABLE_RECEIVER("E0243", "'%s' may be null; check it with 'if let' before using its members"),
    AMBIGUOUS_CALL("E0244", "call of '%s' is ambiguous: both %s and %s apply"),
    JAVA_PRIMITIVE_VALUE("E0245", "a Java '%s' is not a script type; convert it with %s"),
    IF_LET_ALWAYS_MATCHES("E0247", "'if let' needs a pattern that can fail; this one matches every value of type '%s'"),
    RESULT_DISCARDED("E0248", "the result of '%s' is discarded; it can fail with %s"),
    ARGUMENT_FORM_MISPLACED(
            "E0250",
            "'%s' can only be used directly as an argument of a Java call or the value of a Java field assignment"),
    NOT_CONSTRUCTIBLE("E0251", "'%s' cannot be constructed: %s"),
    WRONG_MEMBER_KIND("E0252", "'%s' is %s member; use it through %s"),
    NOT_NULLABLE_TYPE("E0253", "only Java class types and 'string' can be nullable"),
    NULL_TYPE_NOT_INFERRED("E0254", "the type of 'null' cannot be inferred; %s"),
    RESULT_FORM_MISUSED(
            "E0255", "'%s' is a result form and needs a Java call or field read of type '%s' as its argument"),
    NO_VALUE_TO_BIND("E0256", "'%s' holds no value here, so it cannot bind '%s'; write '%s(_)' or '%s()'"),
    TYPE_CONTAINS_ITSELF("E0257", "'%s' contains itself through %s; a struct or sum type cannot contain itself"),
    TYPE_TOO_LARGE("E0258", "'%s' has too many %s: %d, the limit is %d"),
    TYPE_NESTED_TOO_DEEPLY("E0259", "'%s' nests types too deeply: %d levels, the limit is %d"),
    MISSING_FIELD_VALUE("E0260", "'%s' needs a value for '%s'"),
    FIELD_GIVEN_TWICE("E0261", "field '%s' is given twice"),
    TYPE_NOT_INFERRED("E0262", "the type of '%s' cannot be inferred here; store it in a typed variable first"),
    FIELD_OF_JAVA_STRUCT_ASSIGNED(
            "E0263", "cannot assign to a field of '%s', a struct read from Java; assign the whole value"),
    OPERATOR_WITHOUT_OWN_TYPE("E0264", "operator '%s' of '%s' needs a parameter of type '%s'"),
    OPERATOR_PARAMETER_COUNT("E0265", "operator '%s' takes %s"),
    LESS_THAN_NOT_BOOL("E0266", "operator '<' must return 'bool'"),
    AMBIGUOUS_OPERATOR("E0267", "'%s' is ambiguous: both '%s' and '%s' define it"),
    INVALID_TO_STRING("E0268", "'toString' must take only 'self' and return 'string'"),
    MATCH_NOT_EXHAUSTIVE("E0269", "this 'match' does not cover every value: missing case '%s'"),
    ALTERNATIVES_BIND_DIFFERENTLY("E0270", "the alternatives of this pattern bind different names or types: %s"),
    NAME_BOUND_TWICE("E0271", "'%s' is bound twice in this pattern"),
    EMPTY_RANGE_PATTERN("E0272", "this range matches no value"),
    PATTERN_FIELD_COUNT("E0273", "'%s' has %d field%s, but the pattern gives %d"),
    PATTERN_FIELD_MISSING("E0274", "the pattern of '%s' does not mention '%s'; add it or '..'"),
    TYPE_PATTERN_NEVER_MATCHES("E0275", "a value of type '%s' is never a '%s'"),
    MATCH_TOO_COMPLEX("E0276", "%s; split %s"),
    TYPE_ARGUMENT_COUNT("E0277", "'%s' takes %s, found %d"),
    WRONG_CONSTRUCTOR_FORM("E0278", "%s; write '%s'"),
    NOT_RETURNABLE_TO_HOST("E0279", "a value of type '%s' cannot be returned to the host"),
    EMPTY_TYPE_MISPLACED("E0280", "'()' can only be a type argument of 'Option' or 'Result'"),
    CONSTANT_CYCLE("E0281", "'%s' depends on itself through %s"),
    NEVER_TYPE_NOT_INFERRED(
            "E0282", "the type of '%s' cannot be inferred: its initialiser never completes; write the variable's type"),
    INVALID_MAP_KEY(
            "E0283",
            "'%s' cannot be a map key: keys are i32, i64, f32, bool, string, string?, and structs and sum types"
                    + " made only of those"),
    CHANGE_NEEDS_PLACE("E0284", "%s, so it needs a variable or field that can be assigned"),
    CHANGED_DURING_FOR_VAR("E0285", "cannot %s '%s' while a 'for var' loop iterates it"),
    HOST_ARRAY_ASSIGNED("E0286", "'%s' is a host array: its elements can be changed, but not the array itself"),
    WRONG_LOOP_VARIABLES("E0287", "%s"),
    NOT_INDEXABLE("E0288", "cannot index a value of type '%s'"),
    ALIAS_WRITTEN_AFTER_READ(
            "E0289",
            "'%s' is written in an operand after '%s', which its loop iterates, was read: compute that operand in a "
                    + "'let' first"),
    LAMBDA_PARAMETERS_NOT_INFERRED(
            "E0290", "the parameter types of this lambda cannot be inferred; write them, as in 'fn(x: i32) => ...'"),
    LAMBDA_PARAMETER_COUNT("E0291", "this lambda takes %s, but '%s' takes %d"),
    NOT_A_CALLBACK_INTERFACE("E0292", "a function of type '%s' cannot be passed as '%s': %s"),
    NOT_SORTABLE("E0293", "%s"),
    LAMBDA_IN_SNIPPET(
            "E0294",
            "a lambda written in a snippet must be called or passed to a collection member where it is written"),
    NUMERIC_TYPES_MIXED(
            "E0295", "operator '%s' cannot be applied to '%s' and '%s'; convert one operand, as in '%s(...)'"),
    BITWISE_ON_I64("E0296", "operator '%s' does not apply to 'i64'; bitwise operators and shifts take 'i32'"),
    CONSTANT_TRAPS("E0297", "this constant expression traps with '%s'"),
    ENUM_MAPPING_MISMATCH("E0298", "enum '%s' does not match the Java enum %s that the engine maps to it: %s"),

    // Errors about modules, the global scope and events: E03xx.
    MODULE_NOT_INSTALLED("E0301", "no module named '%s' is installed"),
    NOT_EXPORTED("E0302", "module '%s' exports no '%s'"),
    IMPORT_CONFLICT("E0303", "'%s' is imported from module '%s' and already defined in this module%s"),
    IMPORT_CYCLE("E0304", "%s"),
    PRIVATE_TYPE_EXPORTED(
            "E0305", "exported %s '%s' uses '%s', which is private to this module; export '%s' or keep '%s' private"),
    GLOBAL_PATH_TAKEN("E0306", "%s"),
    EVENT_NOT_FOUND("E0307", "no event named '%s' is declared"),
    HANDLER_PARAMETER_COUNT("E0308", "event '%s' has %s, but this handler takes %d"),
    SUBSCRIBE_OUTSIDE_MODULE("E0309", "'subscribe' can only be called in a module's code"),
    PUBLISHED_IN_BATCH("E0310", "'%s' is published by module '%s' of this batch; import '%s' to use it"),
    COROUTINE_MISUSED("E0311", "'%s' is a coroutine: %s"),
    WRONG_COROUTINE_OPERAND("E0312", "%s"),
    WAIT_MISPLACED("E0313", "%s"),
    BUILT_IN_RANDOM_UNAVAILABLE(
            "E0314",
            "'random' is not available: this engine has no built-in random generator; the host must pass a generator "
                    + "to scripts"),
    TICKS_UNAVAILABLE(
            "E0315",
            "'wait ... ticks' needs an engine whose clock counts ticks; this engine's clock counts seconds, so wait "
                    + "for seconds instead"),
    MODULE_VARIABLE_FORBIDDEN(
            "E0316",
            "'%s' is a module variable, which this engine forbids: keep the state in the host, or declare it with"
                    + " 'let' or 'const'"),
    MODULE_COROUTINE_FORBIDDEN(
            "E0317",
            "'%s' is a coroutine fn, which this engine forbids: a coroutine keeps its state in the VM between ticks"),
    GLOBAL_DECLARATION_REFUSED(
            "E0318",
            "'%s' cannot be published: this engine refuses 'global' declarations; export it and import its module"
                    + " instead"),
    IMPORT_REFUSED("E0319", "module '%s' may not import '%s': this engine lets the modules of '%s' import %s"),

    // Warnings: Wxxxx.
    PARAMETER_SHADOWED("W0001", "'%s' shadows a parameter"),
    UNREACHABLE_CODE("W0002", "unreachable code"),
    TOO_MANY_WARNINGS("W0003", "too many warnings; stopping after %d"),
    UNREACHABLE_PATTERN("W0004", "unreachable pattern"),
    BINDING_LOOKS_LIKE_CONSTANT("W0005", "'%s' binds a new name here; %s"),
    UNREAD_RESULT("W0006", "'%s' holds a Result that is never read; its error is ignored"),
    SNAPSHOT_LOOP_CHANGED(
            "W0007",
            "the loop iterates the value '%s' had when it began, and its body changes '%s': "
                    + "write 'for var' to change elements in place"),
    CAPTURED_THEN_CHANGED(
            "W0008",
            "'%s' is captured by value here and changed afterwards; the lambda keeps the value it had when it was"
                    + " created"),
    UNUSED_DEFINITION("W0009", "'%s' is neither exported nor used in this module");

    private final String code;
    private final String messageTemplate;

    DiagnosticCode(String code, String messageTemplate) {
        this.code = code;
        this.messageTemplate = messageTemplate;
    }

    public String code() {
        return code;
    }

    /// Returns the title of the code, which `docs/DIAGNOSTICS.md` gives it after the code: the constant's name in
    /// lower case, its words separated by spaces, such as `unknown name`.
    public String title() {
        return name().toLowerCase(Locale.ROOT).replace('_', ' ');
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
