package be.imgn.script.testsuite;

import be.imgn.script.ScriptType;
import be.imgn.script.internal.syntax.Token;
import be.imgn.script.internal.syntax.TokenKind;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// Reads the value of a `// setup: variable` or `// setup: readonly` directive of a fixture record's type
/// (milestone 4 design 8.3): a parenthesised list of its components, in order, each written as for its type. A
/// number, `true` or `false`, or a quoted string, as a literal of a script, with an optional `-` before a number;
/// `null` for a component annotated `@Nullable`; `Hero("Aria")` for a component of a fixture class, its public
/// constructor taking the literal arguments as in `// setup: object`; a nested record as a parenthesised list.
///
/// Values are read with the script lexer, so literals have exactly the language's syntax and escapes. The record is
/// built when the directive is read, through its canonical constructor.
final class RecordValueParser {

    private static final Map<Class<?>, ScriptType> LITERAL_TYPES = Map.of(
            int.class, ScriptType.I32,
            float.class, ScriptType.F32,
            boolean.class, ScriptType.BOOL,
            String.class, ScriptType.STRING);

    private final List<Token> tokens;
    private final String text;
    private final int line;
    private final Map<String, Class<?>> classNames;
    private final String recordName;
    private int position;

    private RecordValueParser(
            List<Token> tokens, String text, int line, Map<String, Class<?>> classNames, String recordName) {
        this.recordName = recordName;
        this.tokens = tokens;
        this.text = text;
        this.line = line;
        this.classNames = classNames;
    }

    /// Returns the instance of `record` that `text` writes. `classNames` maps the names of the fixture classes, as
    /// the file's engine declares them, to the classes.
    ///
    /// @throws TestScriptException if `text` is not a value of `record`, or its constructor throws
    static Record parse(String text, Class<? extends Record> record, int line, Map<String, Class<?>> classNames) {
        var tokens = SetupDirectiveParser.tokens(text, line, "a value of the record " + record.getSimpleName());
        var parser = new RecordValueParser(tokens, text, line, classNames, record.getSimpleName());
        var value = parser.recordValue(record);
        parser.expect(TokenKind.END_OF_FILE);
        return value;
    }

    /// Reads `(c1, c2, ...)`, one value per component of `record`, and builds the record.
    private Record recordValue(Class<? extends Record> record) {
        expect(TokenKind.LEFT_PARENTHESIS);
        var components = record.getRecordComponents();
        var values = new ArrayList<@Nullable Object>();
        for (var index = 0; index < components.length; index++) {
            if (index > 0) {
                expect(TokenKind.COMMA);
            }
            values.add(componentValue(components[index]));
        }
        expect(TokenKind.RIGHT_PARENTHESIS);
        return construct(record, components, values);
    }

    /// Reads the value of `component`, written as for its type.
    private @Nullable Object componentValue(RecordComponent component) {
        var type = component.getType();
        if (peek().kind() == TokenKind.NULL_KEYWORD && isNullable(component)) {
            position++;
            return null;
        }
        var literalType = LITERAL_TYPES.get(type);
        if (literalType != null) {
            return literalValue(literalType);
        }
        if (type.isRecord()) {
            return recordValue(type.asSubclass(Record.class));
        }
        return objectValue(type);
    }

    /// Reads a literal of `type`, with an optional `-` before a number.
    private Object literalValue(ScriptType type) {
        var negative = peek().kind() == TokenKind.MINUS;
        if (negative) {
            position++;
        }
        var value = SetupDirectiveParser.valueOf(next(), type, negative);
        if (value == null) {
            throw malformed();
        }
        return value;
    }

    /// Reads `CLASS(ARGS)`, a new object of the fixture class named `CLASS`, which must be a `type`.
    private Object objectValue(Class<?> type) {
        var name = next();
        var fixture = classNames.get(name.text());
        if (name.kind() != TokenKind.IDENTIFIER || fixture == null || !type.isAssignableFrom(fixture)) {
            throw new TestScriptException("line " + line + ": '" + name.text() + "' is not a fixture class of type "
                    + type.getSimpleName() + " in '" + text + "'");
        }
        expect(TokenKind.LEFT_PARENTHESIS);
        var arguments = new ArrayList<Object>();
        while (peek().kind() != TokenKind.RIGHT_PARENTHESIS) {
            if (!arguments.isEmpty()) {
                expect(TokenKind.COMMA);
            }
            arguments.add(argumentValue());
        }
        expect(TokenKind.RIGHT_PARENTHESIS);
        var constructor = FixtureClasses.constructorFor(fixture, arguments, line);
        try {
            return constructor.newInstance(arguments.toArray());
        } catch (ReflectiveOperationException exception) {
            throw failure("the fixture constructor " + constructor + " failed: " + exception, exception);
        }
    }

    /// Reads one literal argument of a constructor, of any literal type.
    private Object argumentValue() {
        var argument = new ArrayList<Token>();
        if (peek().kind() == TokenKind.MINUS) {
            argument.add(next());
        }
        argument.add(next());
        return SetupDirectiveParser.argumentValue(argument, text, line);
    }

    private Record construct(
            Class<? extends Record> record, RecordComponent[] components, List<@Nullable Object> values) {
        var parameterTypes = new Class<?>[components.length];
        for (var index = 0; index < components.length; index++) {
            parameterTypes[index] = components[index].getType();
        }
        try {
            return record.getDeclaredConstructor(parameterTypes).newInstance(values.toArray());
        } catch (InvocationTargetException exception) {
            throw failure(
                    "the constructor of " + record.getSimpleName() + " failed: " + exception.getCause(), exception);
        } catch (ReflectiveOperationException exception) {
            throw failure("cannot construct " + record.getSimpleName() + ": " + exception, exception);
        }
    }

    /// Returns whether `component` is a reference annotated `@Nullable`, which may be `null`.
    private static boolean isNullable(RecordComponent component) {
        return component.getAnnotatedType().isAnnotationPresent(Nullable.class);
    }

    private void expect(TokenKind kind) {
        if (next().kind() != kind) {
            throw malformed();
        }
    }

    private Token peek() {
        return tokens.get(position);
    }

    /// Returns the next token; the last token, the end of file, is never passed.
    private Token next() {
        var token = tokens.get(position);
        if (token.kind() != TokenKind.END_OF_FILE) {
            position++;
        }
        return token;
    }

    private TestScriptException malformed() {
        return new TestScriptException("line " + line + ": '" + text + "' is not a value of the record " + recordName);
    }

    private TestScriptException failure(String message, Exception cause) {
        var failure = new TestScriptException("line " + line + ": " + message);
        failure.initCause(cause);
        return failure;
    }
}
