package be.imgn.script.testsuite;

import java.util.Arrays;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/// Reads the answer of a `// setup: migration ANSWER` directive (milestone 7 design 16.6): the words of an
/// [MigrationAnswer.Action], then its target, then, by the action's form, `to NAME`, `by CONVERTER` or `with
/// VALUE`. A target is one word, but the path of a rejected value, which may hold a map key's text, and the
/// name of a function, which may hold `<module initialiser>` or a handler's `on event`.
final class MigrationAnswerParser {

    private static final String TO = " to ";
    private static final String BY = " by ";
    private static final String WITH = " with ";

    private MigrationAnswerParser() {}

    /// Parses `text`, the answer of the directive on line `line`.
    ///
    /// @throws TestScriptException if it is no answer, or names an unknown converter or value
    static MigrationAnswer parse(String text, int line) {
        for (var action : MigrationAnswer.Action.values()) {
            var prefix = action.words() + " ";
            if (text.startsWith(prefix)) {
                var answer = parseRest(action, text.substring(prefix.length()), line);
                if (answer != null) {
                    return answer;
                }
            }
        }
        throw new TestScriptException("line " + line + ": a migration answer is one of " + forms() + ": " + text);
    }

    /// Returns the answer of `action` whose text after the words is `rest`, or `null` if it is not of the action's
    /// form.
    private static @Nullable MigrationAnswer parseRest(MigrationAnswer.Action action, String rest, int line) {
        var separator = switch (action.form()) {
            case TARGET -> null;
            case RENAME -> TO;
            case CONVERT -> BY;
            case REPLACE -> WITH;
        };
        if (separator == null) {
            return isTarget(action, rest) ? new MigrationAnswer(line, action, rest, null) : null;
        }
        var split = rest.lastIndexOf(separator);
        if (split < 0) {
            return null;
        }
        var target = rest.substring(0, split);
        var argument = rest.substring(split + separator.length());
        if (!isTarget(action, target)
                || argument.isBlank()
                || (action.form() != MigrationAnswer.Form.REPLACE && argument.contains(" "))) {
            return null;
        }
        var answer = new MigrationAnswer(line, action, target, argument);
        // Unknown converters and values fail when the file is read, not when a restore asks.
        answer.resolution();
        return answer;
    }

    /// Returns whether `target` is a target of `action`: one word, or any text for the path of a value or the name
    /// of a function.
    private static boolean isTarget(MigrationAnswer.Action action, String target) {
        if (target.isBlank()) {
            return false;
        }
        var mayHoldSpaces = switch (action) {
            case DROP_VALUE, REPLACE_VALUE, REBIND, RENAME_FUNCTION, UNAVAILABLE, CANCEL_FUNCTION, ACCEPT -> true;
            default -> false;
        };
        return mayHoldSpaces || !target.contains(" ");
    }

    /// Returns the forms of the answers, for the message of a malformed one.
    static String forms() {
        return Arrays.stream(MigrationAnswer.Action.values())
                .map(action -> action.words() + " X"
                        + switch (action.form()) {
                            case TARGET -> "";
                            case RENAME -> " to Y";
                            case CONVERT -> " by CONVERTER";
                            case REPLACE -> " with VALUE";
                        })
                .collect(Collectors.joining(", "));
    }
}
