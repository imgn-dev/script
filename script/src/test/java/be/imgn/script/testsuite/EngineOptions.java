package be.imgn.script.testsuite;

import java.util.regex.Pattern;

/// The options of the engine a test file runs on that its `// setup: engine EDIT` directives change: `without
/// random` builds it without the built-in random generator ([Engine.Builder#builtInRandom(boolean)]), `exposed
/// members only` so that scripts see only the members the class directives expose
/// ([Engine.Builder#exposedMembersOnly(boolean)]), `ticks per second N` with a clock in ticks
/// ([Engine.Builder#ticksPerSecond(int)]).
///
/// @param builtInRandom whether the engine has the built-in random generator
/// @param exposedMembersOnly whether scripts see only exposed members
/// @param ticksPerSecond the ticks per second of its clock, 0 for a clock in seconds
record EngineOptions(boolean builtInRandom, boolean exposedMembersOnly, int ticksPerSecond) {

    /// The options of the standard engines.
    static final EngineOptions DEFAULT = new EngineOptions(true, false, 0);

    private static final Pattern TICKS = Pattern.compile("^ticks per second ([1-9][0-9]{0,8})$");

    /// Returns whether these are the options of the standard engines, which a file with other options does not
    /// share.
    boolean isDefault() {
        return equals(DEFAULT);
    }

    /// Returns these options with the edit `edit`, the text after `setup: engine `, of the directive on line
    /// `line`: `without random`, `exposed members only` or `ticks per second N`.
    ///
    /// @throws TestScriptException if the edit is malformed
    EngineOptions with(String edit, int line) {
        var ticks = TICKS.matcher(edit);
        if (ticks.matches()) {
            return new EngineOptions(builtInRandom, exposedMembersOnly, Integer.parseInt(ticks.group(1)));
        }
        return switch (edit) {
            case "without random" -> new EngineOptions(false, exposedMembersOnly, ticksPerSecond);
            case "exposed members only" -> new EngineOptions(builtInRandom, true, ticksPerSecond);
            default ->
                throw new TestScriptException("line " + line + ": an engine directive is // setup: engine without "
                        + "random, // setup: engine exposed members only or // setup: engine ticks per second N: "
                        + edit);
        };
    }
}
