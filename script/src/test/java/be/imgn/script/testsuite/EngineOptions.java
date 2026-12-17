package be.imgn.script.testsuite;

/// The options of the engine a test file runs on that its `// setup: engine EDIT` directives change: `without
/// random` builds it without the built-in random generator ([Engine.Builder#builtInRandom(boolean)]).
///
/// @param builtInRandom whether the engine has the built-in random generator
record EngineOptions(boolean builtInRandom) {

    /// The options of the standard engines.
    static final EngineOptions DEFAULT = new EngineOptions(true);

    /// Returns whether these are the options of the standard engines, which a file with other options does not
    /// share.
    boolean isDefault() {
        return equals(DEFAULT);
    }

    /// Returns these options with the edit `edit`, the text after `setup: engine `, of the directive on line
    /// `line`: `without random`.
    ///
    /// @throws TestScriptException if the edit is malformed
    EngineOptions with(String edit, int line) {
        if ("without random".equals(edit)) {
            return new EngineOptions(false);
        }
        throw new TestScriptException(
                "line " + line + ": an engine directive is // setup: engine without random: " + edit);
    }
}
