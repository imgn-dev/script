package be.imgn.script.testsuite;

import be.imgn.script.ScriptType;
import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.syntax.Lexer;
import be.imgn.script.internal.syntax.SourceText;
import be.imgn.script.internal.syntax.Token;
import be.imgn.script.internal.syntax.TokenKind;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/// Reads the `// setup:` directives (milestone 2 design 12.1): `seed N`, which seeds the VM's random generator,
/// `function FIXTURE [as PATH]`, which defines one of the fixture functions of [TestFixtures], and `variable`,
/// `readonly` and `constant`, each `PATH: TYPE = VALUE`, where `VALUE` is a literal written as in a script.
///
/// The value is read with the script lexer, so it has exactly the language's syntax and escapes: one literal token
/// of the type, with an optional `-` before a number. The path is checked by the VM when the step is performed.
final class SetupDirectiveParser {

    private static final Pattern DEFINITION =
            Pattern.compile("^setup: (variable|readonly|constant) ([^\\s:]+): (\\S+) = (.+)$");

    private static final Pattern FUNCTION = Pattern.compile("^setup: function (\\S+)(?: as (\\S+))?$");

    private static final Pattern SEED = Pattern.compile("^setup: seed (-?[0-9]+)$");

    private static final Map<String, ScriptType> TYPES =
            Map.of("i32", ScriptType.I32, "f32", ScriptType.F32, "bool", ScriptType.BOOL, "string", ScriptType.STRING);

    private SetupDirectiveParser() {}

    /// Parses the directive `comment`, the text after `//`, on line `line`.
    ///
    /// @throws TestScriptException if it is not a valid setup directive
    static SetupStep parse(String comment, int line) {
        var function = FUNCTION.matcher(comment.stripTrailing());
        if (function.matches()) {
            return parseFunction(function.group(1), function.group(2), line);
        }
        var seed = SEED.matcher(comment.stripTrailing());
        if (seed.matches()) {
            return new SetupStep.Seed(line, parseSeed(seed.group(1), line));
        }
        var definition = DEFINITION.matcher(comment.stripTrailing());
        if (!definition.matches()) {
            throw new TestScriptException("line " + line + ": malformed setup directive: // " + comment);
        }
        var type = TYPES.get(definition.group(3));
        if (type == null) {
            throw new TestScriptException("line " + line + ": unknown type '" + definition.group(3) + "' in setup "
                    + "directive; use i32, f32, bool or string");
        }
        var path = definition.group(2);
        var value = literalValue(definition.group(4), type, line);
        return switch (definition.group(1)) {
            case "constant" -> new SetupStep.DefineConstant(line, path, type, value);
            case "readonly" -> new SetupStep.DefineVariable(line, path, type, value, true);
            default -> new SetupStep.DefineVariable(line, path, type, value, false);
        };
    }

    /// Returns the step that defines the fixture function `fixture` under `path`, or under its own name when `path`
    /// is `null`.
    private static SetupStep parseFunction(String fixture, @Nullable String path, int line) {
        if (!TestFixtures.exists(fixture)) {
            throw new TestScriptException("line " + line + ": unknown fixture function '" + fixture + "'");
        }
        return new SetupStep.DefineFunction(line, fixture, path == null ? fixture : path);
    }

    /// Returns the seed written `digits`, a decimal `long` with an optional `-`.
    private static long parseSeed(String digits, int line) {
        try {
            return Long.parseLong(digits);
        } catch (NumberFormatException _) {
            throw new TestScriptException("line " + line + ": the seed " + digits + " is not a 64-bit integer");
        }
    }

    /// Returns the value of the literal `text`, which must be of `type`.
    private static Object literalValue(String text, ScriptType type, int line) {
        var source = new SourceText("setup", text);
        var diagnostics = new DiagnosticBag(source);
        var tokens = Lexer.tokenize(source, diagnostics);
        if (diagnostics.hasErrors()) {
            throw invalidValue(text, type, line);
        }
        var negative = tokens.getFirst().kind() == TokenKind.MINUS;
        var literal = tokens.subList(negative ? 1 : 0, tokens.size());
        if (literal.size() != 2) {
            throw invalidValue(text, type, line);
        }
        var token = literal.getFirst();
        var value = valueOf(token, type, negative);
        if (value == null) {
            throw invalidValue(text, type, line);
        }
        return value;
    }

    /// Returns the value of `token` as a literal of `type`, negated if `negative`, or `null` if it is not one.
    private static @Nullable Object valueOf(Token token, ScriptType type, boolean negative) {
        if (type == ScriptType.I32 || type == ScriptType.F32) {
            return numberValue(token, type, negative);
        }
        return negative ? null : nonNumberValue(token, type);
    }

    private static @Nullable Object numberValue(Token token, ScriptType type, boolean negative) {
        var kind = token.kind();
        if (type == ScriptType.I32 && kind == TokenKind.INTEGER_LITERAL) {
            var magnitude = token.integerValue();
            var value = negative ? -magnitude : magnitude;
            return value == (int) value ? Integer.valueOf((int) value) : null;
        }
        if (type == ScriptType.F32 && kind == TokenKind.FLOAT_LITERAL) {
            return negative ? -token.floatValue() : token.floatValue();
        }
        return null;
    }

    private static @Nullable Object nonNumberValue(Token token, ScriptType type) {
        var kind = token.kind();
        if (type == ScriptType.BOOL && (kind == TokenKind.TRUE_KEYWORD || kind == TokenKind.FALSE_KEYWORD)) {
            return kind == TokenKind.TRUE_KEYWORD;
        }
        return type == ScriptType.STRING && kind == TokenKind.STRING_LITERAL ? token.stringValue() : null;
    }

    private static TestScriptException invalidValue(String text, ScriptType type, int line) {
        return new TestScriptException(
                "line " + line + ": '" + text + "' is not a literal of type '" + type.name() + "'");
    }
}
