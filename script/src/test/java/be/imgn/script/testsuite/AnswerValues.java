package be.imgn.script.testsuite;

import be.imgn.script.internal.syntax.TokenKind;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/// The values and the converters of the answers of `// setup: migration` (milestone 7 design 9.5, X9): what a
/// `replace` gives and what a `convert` runs, both on scalar host values.
final class AnswerValues {

    /// The converters a `convert` answer names.
    static final List<String> CONVERTERS = List.of("double", "float", "int", "text", "failing");

    /// The message of the exception the converter `failing` throws.
    static final String FAILING_MESSAGE = "the test's converter refuses every value";

    private static final Pattern ENUM_CONSTANT = Pattern.compile("^([A-Z]\\w*)\\.(\\w+)$");

    private static final String NULL = "null";

    private AnswerValues() {}

    /// Returns the value written `text`: `null`, a literal of `i32`, `f32`, `bool` or `string`, or a constant
    /// `Class.CONSTANT` of a fixture enum.
    ///
    /// @throws TestScriptException if it is none of these
    static @Nullable Object valueOf(String text, int line) {
        if (text.equals(NULL)) {
            return null;
        }
        var constant = ENUM_CONSTANT.matcher(text);
        if (constant.matches()) {
            return enumConstant(constant.group(1), constant.group(2), line);
        }
        var tokens = new ArrayList<>(SetupDirectiveParser.tokens(text, line, "a value"));
        if (tokens.getLast().kind() == TokenKind.END_OF_FILE) {
            tokens.removeLast();
        }
        return SetupDirectiveParser.argumentValue(tokens, text, line);
    }

    /// Returns the converter named `name`: `double` doubles a number, `float` and `int` convert one, `text` gives
    /// the text of any value, and `failing` throws.
    ///
    /// @throws TestScriptException if no converter has that name
    static Function<@Nullable Object, @Nullable Object> converterOf(String name, int line) {
        return switch (name) {
            case "double" -> AnswerValues::doubled;
            case "float" -> value -> ((Number) requireValue(value)).floatValue();
            case "int" -> value -> ((Number) requireValue(value)).intValue();
            case "text" -> String::valueOf;
            case "failing" ->
                _ -> {
                    throw new IllegalStateException(FAILING_MESSAGE);
                };
            default ->
                throw new TestScriptException(
                        "line " + line + ": no converter named '" + name + "'; use one of " + CONVERTERS);
        };
    }

    private static Object doubled(@Nullable Object value) {
        return switch (requireValue(value)) {
            case Integer number -> number * 2;
            case Float number -> number * 2;
            default -> throw new IllegalStateException("the converter double takes a number, not " + value);
        };
    }

    private static Object requireValue(@Nullable Object value) {
        if (value == null) {
            throw new IllegalStateException("the converter takes a value, not null");
        }
        return value;
    }

    private static Object enumConstant(String className, String constant, int line) {
        var fixture = FixtureClasses.classes().get(className);
        var constants = fixture == null ? null : fixture.getEnumConstants();
        if (constants == null) {
            throw new TestScriptException("line " + line + ": '" + className + "' is no fixture enum");
        }
        for (var candidate : constants) {
            if (((Enum<?>) candidate).name().equals(constant)) {
                return candidate;
            }
        }
        throw new TestScriptException(
                "line " + line + ": the fixture enum " + className + " has no constant " + constant);
    }
}
