package be.imgn.script.testsuite;

/// The options of the engine a test file runs on that its `// setup: engine EDIT` directives change: `without
/// random` builds it without the built-in random generator ([Engine.Builder#builtInRandom(boolean)]), `exposed
/// members only` so that scripts see only the members the class directives expose
/// ([Engine.Builder#exposedMembersOnly(boolean)]).
///
/// @param builtInRandom whether the engine has the built-in random generator
/// @param exposedMembersOnly whether scripts see only exposed members
record EngineOptions(boolean builtInRandom, boolean exposedMembersOnly) {

    /// The options of the standard engines.
    static final EngineOptions DEFAULT = new EngineOptions(true, false);

    /// Returns whether these are the options of the standard engines, which a file with other options does not
    /// share.
    boolean isDefault() {
        return equals(DEFAULT);
    }

    /// Returns these options with the edit `edit`, the text after `setup: engine `, of the directive on line
    /// `line`: `without random` or `exposed members only`.
    ///
    /// @throws TestScriptException if the edit is malformed
    EngineOptions with(String edit, int line) {
        return switch (edit) {
            case "without random" -> new EngineOptions(false, exposedMembersOnly);
            case "exposed members only" -> new EngineOptions(builtInRandom, true);
            default ->
                throw new TestScriptException("line " + line + ": an engine directive is // setup: engine without "
                        + "random or // setup: engine exposed members only: " + edit);
        };
    }
}
