package be.imgn.script.testsuite;

import static java.util.Objects.requireNonNull;

import be.imgn.script.ResourceLimits;
import be.imgn.script.ScriptType;
import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.syntax.Lexer;
import be.imgn.script.internal.syntax.SourceText;
import be.imgn.script.internal.syntax.Token;
import be.imgn.script.internal.syntax.TokenKind;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/// Reads the `// setup:` directives that the host performs through the VM (milestone 2 design 12.1, milestone 3
/// design 13.1): `seed N`, which seeds the VM's random generator; `function FIXTURE [as PATH]`, which defines
/// one of the fixture functions of [TestFixtures]; `variable`, `readonly` and `constant`, each `PATH: TYPE =
/// VALUE`, where `VALUE` is a literal written as in a script, or `null` under a nullable type; `[readonly]
/// object PATH = FIXTURE(ARGS)`, a global variable holding a new instance of a fixture class; and `hostarray
/// PATH: TYPE = [v1, v2, ...]`, a host array of `i32`, `f32`, `bool` or a fixture record, bound to new arrays
/// holding the elements (milestone 5 design 6), each a literal or a record's value as for a variable; `permit
/// replacement PATH by MODULE`, which permits a module to replace a function (milestone 6 design 7.3);
/// `event traps continue` or `event traps stop`, which sets a listener of event handler traps (milestone 6
/// design 9.5); `save and restore`, which continues the file in a VM restored from a save of its VM; and
/// `migration ANSWER`, an answer of the migration of the file's restores (milestone 7 design 16.6).
///
/// `TYPE` is `i32`, `f32`, `bool`, `string` or the name of a fixture class as the file's engine names it, followed by
/// `?` for a nullable type (`string` and classes only). A variable may also be of a fixture record's type, its value
/// a parenthesised list of components that [RecordValueParser] reads (milestone 4 design 8.3). Values and arguments
/// are read with the script lexer, so they have exactly the language's syntax and escapes: one literal token, with an
/// optional `-` before a number. The path is checked by the VM when the step is performed. `// setup: class`
/// directives are read by [ClassDirectiveParser].
final class SetupDirectiveParser {

    private static final Pattern DEFINITION =
            Pattern.compile("^setup: (variable|readonly|constant) ([^\\s:]+): (\\S+) = (.+)$");

    private static final Pattern OBJECT =
            Pattern.compile("^setup: (readonly )?object ([^\\s=]+) = ([A-Za-z_][A-Za-z0-9_]*)\\((.*)\\)$");

    private static final Pattern FUNCTION = Pattern.compile("^setup: function (\\S+)(?: as (\\S+))?$");

    private static final Pattern PERMIT_REPLACEMENT = Pattern.compile("^setup: permit replacement (\\S+) by (\\S+)$");

    private static final Pattern MODULE_SWITCH = Pattern.compile("^setup: (disable|enable) (\\S+)$");

    private static final Pattern WATCH = Pattern.compile("^setup: watch (\\S+)(?: in (\\S+))?$");

    private static final Pattern EVENT_TRAPS = Pattern.compile("^setup: event traps (continue|stop)$");

    private static final Pattern SAVE_AND_RESTORE =
            Pattern.compile("^setup: save (?:modules ([\\w.]+(?:, [\\w.]+)*) )?and restore$");

    private static final Pattern MIGRATION = Pattern.compile("^setup: migration (.+)$");

    private static final Pattern SEED = Pattern.compile("^setup: seed (-?[0-9]+)$");

    private static final Pattern HOST_ARRAY = Pattern.compile("^setup: hostarray ([^\\s:]+): (\\S+) = \\[(.*)\\]$");

    private static final Pattern LIMITS = Pattern.compile("^setup: limits (.+)$");

    /// One component of a `limits` directive: `NAME=VALUE`.
    private static final Pattern LIMIT = Pattern.compile("^(\\w+)=([0-9]+)$");

    private static final Map<String, ScriptType> TYPES =
            Map.of("i32", ScriptType.I32, "f32", ScriptType.F32, "bool", ScriptType.BOOL, "string", ScriptType.STRING);

    /// The scalar element types of a host array.
    private static final Map<String, ScriptType> HOST_ARRAY_SCALARS =
            Map.of("i32", ScriptType.I32, "f32", ScriptType.F32, "bool", ScriptType.BOOL);

    private static final String NULL = "null";

    private SetupDirectiveParser() {}

    /// Parses the directive `comment`, the text after `//`, on line `line`. `classNames` maps the names of the
    /// fixture classes, as the file's engine declares them, to the classes.
    ///
    /// @throws TestScriptException if it is not a valid setup directive
    static SetupStep parse(String comment, int line, Map<String, Class<?>> classNames) {
        var text = comment.stripTrailing();
        var function = FUNCTION.matcher(text);
        if (function.matches()) {
            return parseFunction(function.group(1), function.group(2), line);
        }
        var seed = SEED.matcher(text);
        if (seed.matches()) {
            return new SetupStep.Seed(line, parseSeed(seed.group(1), line));
        }
        var hostArray = HOST_ARRAY.matcher(text);
        if (hostArray.matches()) {
            return parseHostArray(hostArray, line, classNames);
        }
        return parseRestoreOrGlobal(text, comment, line, classNames);
    }

    /// Parses `text`, the directive `comment` stripped, as a `save and restore` or `migration` directive
    /// (milestone 7 design 16.6), a `limits` directive (milestone 8), or else as [#parseGlobal] does.
    private static SetupStep parseRestoreOrGlobal(
            String text, String comment, int line, Map<String, Class<?>> classNames) {
        var saveAndRestore = SAVE_AND_RESTORE.matcher(text);
        if (saveAndRestore.matches()) {
            var modules = saveAndRestore.group(1);
            return new SetupStep.SaveAndRestore(line, modules == null ? null : List.of(modules.split(", ")));
        }
        var migration = MIGRATION.matcher(text);
        if (migration.matches()) {
            return new SetupStep.Migrate(line, MigrationAnswerParser.parse(migration.group(1), line));
        }
        var limits = LIMITS.matcher(text);
        if (limits.matches()) {
            return new SetupStep.Limits(line, parseLimits(limits.group(1), line));
        }
        return parseGlobal(text, comment, line, classNames);
    }

    /// Parses `text`, a stripped directive, as an `event traps`, `disable` or `enable` directive (milestone 8 design
    /// 16.1), or a `watch` directive (milestone 9 design 3); returns `null` if it is none of them.
    private static @Nullable SetupStep parsePolicy(String text, int line) {
        var eventTraps = EVENT_TRAPS.matcher(text);
        if (eventTraps.matches()) {
            return new SetupStep.EventTraps(line, eventTraps.group(1).equals("stop"));
        }
        var moduleSwitch = MODULE_SWITCH.matcher(text);
        if (moduleSwitch.matches()) {
            return new SetupStep.SwitchModule(
                    line, moduleSwitch.group(2), moduleSwitch.group(1).equals("enable"));
        }
        var watch = WATCH.matcher(text);
        if (watch.matches()) {
            return new SetupStep.Watch(line, watch.group(1), watch.group(2));
        }
        return null;
    }

    /// Parses `text`, the directive `comment` stripped, as an `event traps`, `disable`, `enable`, `object`,
    /// `variable`, `readonly`, `constant` or `permit replacement` directive.
    private static SetupStep parseGlobal(String text, String comment, int line, Map<String, Class<?>> classNames) {
        var policy = parsePolicy(text, line);
        if (policy != null) {
            return policy;
        }
        var permit = PERMIT_REPLACEMENT.matcher(text);
        if (permit.matches()) {
            return new SetupStep.PermitReplacement(line, permit.group(1), permit.group(2));
        }
        var object = OBJECT.matcher(text);
        if (object.matches()) {
            return parseObject(object, line, classNames);
        }
        var definition = DEFINITION.matcher(text);
        if (!definition.matches()) {
            throw new TestScriptException("line " + line + ": malformed setup directive: // " + comment);
        }
        return parseDefinition(definition, line, classNames);
    }

    /// Returns the step that defines the fixture function `fixture` under `path`, or under its own name when `path`
    /// is `null`.
    private static SetupStep parseFunction(String fixture, @Nullable String path, int line) {
        if (!TestFixtures.exists(fixture)) {
            throw new TestScriptException("line " + line + ": unknown fixture function '" + fixture + "'");
        }
        return new SetupStep.DefineFunction(line, fixture, path == null ? fixture : path);
    }

    /// Returns the step of `hostarray PATH: TYPE = [v1, v2, ...]`, matched by `hostArray`: each element a literal of
    /// `i32`, `f32` or `bool`, or a value of a fixture record as [RecordValueParser] reads it.
    private static SetupStep parseHostArray(Matcher hostArray, int line, Map<String, Class<?>> classNames) {
        var typeName = hostArray.group(2);
        var record = FixtureClasses.structRecord(typeName);
        var scalarType = HOST_ARRAY_SCALARS.get(typeName);
        if (record == null && scalarType == null) {
            throw new TestScriptException("line " + line + ": a host array holds i32, f32, bool or a fixture record, "
                    + "not '" + typeName + "'");
        }
        var elements = new ArrayList<Object>();
        for (var element : elementTexts(hostArray.group(3), line)) {
            elements.add(
                    record != null
                            ? RecordValueParser.parse(element, record, line, classNames)
                            : literalValue(element, requireNonNull(scalarType), line));
        }
        var type = record != null ? ScriptType.of(record) : requireNonNull(scalarType);
        return new SetupStep.DefineHostArray(line, hostArray.group(1), type, elements);
    }

    /// Returns the elements of `text`, the inside of a list, split at the commas outside parentheses; none if it is
    /// blank.
    private static List<String> elementTexts(String text, int line) {
        var elements = new ArrayList<String>();
        if (text.isBlank()) {
            return elements;
        }
        var depth = 0;
        var start = 0;
        for (var index = 0; index < text.length(); index++) {
            switch (text.charAt(index)) {
                case '(' -> depth++;
                case ')' -> depth--;
                case ',' -> {
                    if (depth == 0) {
                        elements.add(text.substring(start, index).strip());
                        start = index + 1;
                    }
                }
                default -> {
                    // Part of an element.
                }
            }
            if (depth < 0) {
                throw new TestScriptException("line " + line + ": unbalanced parentheses in '[" + text + "]'");
            }
        }
        elements.add(text.substring(start).strip());
        return elements;
    }

    /// Returns the limits of `// setup: limits COMPONENTS` (milestone 8 plan, step 1): `none`, or `NAME=VALUE`
    /// pairs separated by spaces, each setting one component of [ResourceLimits#NONE].
    private static ResourceLimits parseLimits(String components, int line) {
        var limits = ResourceLimits.NONE;
        if ("none".equals(components)) {
            return limits;
        }
        for (var component : components.split(" ", -1)) {
            var matcher = LIMIT.matcher(component);
            if (!matcher.matches()) {
                throw new TestScriptException("line " + line + ": a limit is NAME=VALUE, VALUE positive: " + component);
            }
            limits = withLimit(limits, matcher.group(1), parseLimit(matcher.group(1), matcher.group(2), line), line);
        }
        return limits;
    }

    /// Returns the value `digits` of the limit `name`: positive, or 0 for the allocation budget, which then traps on
    /// any charge.
    private static long parseLimit(String name, String digits, int line) {
        try {
            var value = Long.parseLong(digits);
            if (value > 0 || (value == 0 && "allocationBudget".equals(name))) {
                return value;
            }
        } catch (NumberFormatException _) {
            // Reported below, as a value out of range.
        }
        throw new TestScriptException("line " + line + ": a limit must be positive and fit its component: " + digits);
    }

    private static ResourceLimits withLimit(ResourceLimits limits, String name, long value, int line) {
        return switch (name) {
            case "executionBudget" -> limits.withExecutionBudget(value);
            case "allocationBudget" -> limits.withAllocationBudget(value);
            case "callDepth" -> limits.withCallDepth(intLimit(name, value, line));
            case "maxCollectionLength" -> limits.withMaxCollectionLength(intLimit(name, value, line));
            case "maxStringLength" -> limits.withMaxStringLength(intLimit(name, value, line));
            case "maxVmSize" -> limits.withMaxVmSize(value);
            case "maxSubscriptions" -> limits.withMaxSubscriptions(intLimit(name, value, line));
            case "maxCoroutines" -> limits.withMaxCoroutines(intLimit(name, value, line));
            default -> throw new TestScriptException("line " + line + ": no limit is named " + name);
        };
    }

    /// Returns `value`, the value of the `int` component `name`, if it fits an `int`.
    private static int intLimit(String name, long value, int line) {
        if (value > Integer.MAX_VALUE) {
            throw new TestScriptException("line " + line + ": " + name + " must fit an int: " + value);
        }
        return (int) value;
    }

    /// Returns the seed written `digits`, a decimal `long` with an optional `-`.
    private static long parseSeed(String digits, int line) {
        try {
            return Long.parseLong(digits);
        } catch (NumberFormatException _) {
            throw new TestScriptException("line " + line + ": the seed " + digits + " is not a 64-bit integer");
        }
    }

    /// Returns the step of `[readonly] object PATH = FIXTURE(ARGS)`, matched by `object`.
    private static SetupStep parseObject(Matcher object, int line, Map<String, Class<?>> classNames) {
        var fixture = classNames.get(object.group(3));
        if (fixture == null) {
            throw new TestScriptException("line " + line + ": unknown fixture class '" + object.group(3) + "'");
        }
        var arguments = argumentValues(object.group(4), line);
        var constructor = FixtureClasses.constructorFor(fixture, arguments, line);
        return new SetupStep.DefineObject(line, object.group(2), constructor, arguments, object.group(1) != null);
    }

    /// Returns the step of `variable`, `readonly` or `constant`, `PATH: TYPE = VALUE`, matched by `definition`.
    private static SetupStep parseDefinition(Matcher definition, int line, Map<String, Class<?>> classNames) {
        var typeName = definition.group(3);
        var nullable = typeName.endsWith("?");
        var baseName = nullable ? typeName.substring(0, typeName.length() - 1) : typeName;
        var record = FixtureClasses.structRecord(baseName);
        if (record != null) {
            return parseRecordVariable(definition, record, nullable, line, classNames);
        }
        var builtInType = TYPES.get(baseName);
        var type = typeOf(typeName, builtInType, classNames.get(baseName), nullable, line);
        var path = definition.group(2);
        var valueText = definition.group(4);
        return switch (definition.group(1)) {
            case "constant" -> {
                if (nullable || builtInType == null) {
                    throw new TestScriptException(
                            "line " + line + ": a constant is of type i32, f32, bool or string, not " + typeName);
                }
                yield new SetupStep.DefineConstant(line, path, type, literalValue(valueText, builtInType, line));
            }
            case "readonly" ->
                new SetupStep.DefineVariable(
                        line, path, type, variableValue(valueText, typeName, type, builtInType, line), true);
            default ->
                new SetupStep.DefineVariable(
                        line, path, type, variableValue(valueText, typeName, type, builtInType, line), false);
        };
    }

    /// Returns the step of `variable` or `readonly`, `PATH: RECORD = (v1, v2, ...)`, matched by `definition`, for the
    /// fixture record `record` (milestone 4 design 8.3): a global variable of its struct, which is never nullable.
    private static SetupStep parseRecordVariable(
            Matcher definition,
            Class<? extends Record> record,
            boolean nullable,
            int line,
            Map<String, Class<?>> classNames) {
        var kind = definition.group(1);
        if (nullable || kind.equals("constant")) {
            throw new TestScriptException("line " + line + ": a fixture record is the type of a variable, never "
                    + "nullable and never a constant's, not '" + definition.group(3) + "' of a " + kind);
        }
        var value = RecordValueParser.parse(definition.group(4), record, line, classNames);
        return new SetupStep.DefineVariable(
                line, definition.group(2), ScriptType.of(record), value, kind.equals("readonly"));
    }

    /// Returns the type written `typeName`: the built-in type `builtInType` or the class `fixture`, whichever is not
    /// `null`, made nullable if `nullable`.
    private static ScriptType typeOf(
            String typeName, @Nullable ScriptType builtInType, @Nullable Class<?> fixture, boolean nullable, int line) {
        ScriptType type;
        if (builtInType != null) {
            type = builtInType;
        } else if (fixture != null) {
            type = ScriptType.of(fixture);
        } else {
            throw new TestScriptException("line " + line + ": unknown type '" + typeName + "' in setup directive; use "
                    + "i32, f32, bool, string or a fixture class, followed by '?' for a nullable string or class");
        }
        if (nullable && builtInType != null && !builtInType.equals(ScriptType.STRING)) {
            throw new TestScriptException(
                    "line " + line + ": '" + typeName + "' is not a type: only 'string' and classes can be nullable");
        }
        return nullable ? type.nullable() : type;
    }

    /// Returns the initial value of a global variable of `type`, written `text`: `null`, or a literal of the
    /// built-in type `builtInType`.
    private static @Nullable Object variableValue(
            String text, String typeName, ScriptType type, @Nullable ScriptType builtInType, int line) {
        if (text.equals(NULL)) {
            if (!type.isNullable()) {
                throw new TestScriptException("line " + line + ": 'null' needs a nullable type, such as '" + typeName
                        + "?', not '" + typeName + "'");
            }
            return null;
        }
        if (builtInType == null) {
            throw new TestScriptException("line " + line + ": a global variable of type '" + typeName + "' starts "
                    + "as 'null'; '// setup: object' defines one holding an object");
        }
        return literalValue(text, builtInType, line);
    }

    /// Returns the values of `text`, literals separated by commas, possibly none.
    private static List<Object> argumentValues(String text, int line) {
        var values = new ArrayList<Object>();
        if (text.isBlank()) {
            return values;
        }
        var argument = new ArrayList<Token>();
        for (var token : tokens(text, line, "a list of literal arguments")) {
            var kind = token.kind();
            if (kind == TokenKind.COMMA || kind == TokenKind.END_OF_FILE) {
                values.add(argumentValue(argument, text, line));
                argument.clear();
            } else {
                argument.add(token);
            }
        }
        return values;
    }

    /// Returns the value of one argument, the `tokens` of a literal of any type, with an optional `-` before a number.
    static Object argumentValue(List<Token> tokens, String text, int line) {
        var negative = !tokens.isEmpty() && tokens.getFirst().kind() == TokenKind.MINUS;
        var literal = tokens.subList(negative ? 1 : 0, tokens.size());
        Object value = null;
        if (literal.size() == 1) {
            var token = literal.getFirst();
            var type = switch (token.kind()) {
                case INTEGER_LITERAL -> ScriptType.I32;
                case FLOAT_LITERAL -> ScriptType.F32;
                case TRUE_KEYWORD, FALSE_KEYWORD -> ScriptType.BOOL;
                default -> ScriptType.STRING;
            };
            value = valueOf(token, type, negative);
        }
        if (value == null) {
            throw new TestScriptException("line " + line + ": '" + text + "' is not a list of literal arguments");
        }
        return value;
    }

    /// Returns the value of the literal `text`, which must be of `type`.
    private static Object literalValue(String text, ScriptType type, int line) {
        var tokens = tokens(text, line, "a literal of type '" + type.name() + "'");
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

    /// Returns the tokens of `text`, ending with the end of file, or fails saying that it is not `expected`.
    static List<Token> tokens(String text, int line, String expected) {
        var source = new SourceText("setup", text);
        var diagnostics = new DiagnosticBag(source);
        var tokens = Lexer.tokenize(source, diagnostics);
        if (diagnostics.hasErrors()) {
            throw new TestScriptException("line " + line + ": '" + text + "' is not " + expected);
        }
        return tokens;
    }

    /// Returns the value of `token` as a literal of `type`, negated if `negative`, or `null` if it is not one.
    static @Nullable Object valueOf(Token token, ScriptType type, boolean negative) {
        if (type.equals(ScriptType.I32) || type.equals(ScriptType.F32)) {
            return numberValue(token, type, negative);
        }
        return negative ? null : nonNumberValue(token, type);
    }

    private static @Nullable Object numberValue(Token token, ScriptType type, boolean negative) {
        var kind = token.kind();
        if (type.equals(ScriptType.I32) && kind == TokenKind.INTEGER_LITERAL) {
            var magnitude = token.integerValue();
            var value = negative ? -magnitude : magnitude;
            return value == (int) value ? Integer.valueOf((int) value) : null;
        }
        if (type.equals(ScriptType.F32) && kind == TokenKind.FLOAT_LITERAL) {
            return negative ? -token.floatValue() : token.floatValue();
        }
        return null;
    }

    private static @Nullable Object nonNumberValue(Token token, ScriptType type) {
        var kind = token.kind();
        if (type.equals(ScriptType.BOOL) && (kind == TokenKind.TRUE_KEYWORD || kind == TokenKind.FALSE_KEYWORD)) {
            return kind == TokenKind.TRUE_KEYWORD;
        }
        return type.equals(ScriptType.STRING) && kind == TokenKind.STRING_LITERAL ? token.stringValue() : null;
    }

    private static TestScriptException invalidValue(String text, ScriptType type, int line) {
        return new TestScriptException(
                "line " + line + ": '" + text + "' is not a literal of type '" + type.name() + "'");
    }
}
