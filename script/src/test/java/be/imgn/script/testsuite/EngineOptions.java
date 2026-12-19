package be.imgn.script.testsuite;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/// The options of the engine a test file runs on that its `// setup: engine EDIT` directives change: `without
/// random` builds it without the built-in random generator ([Engine.Builder#builtInRandom(boolean)]), `exposed
/// members only` so that scripts see only the members the class directives expose
/// ([Engine.Builder#exposedMembersOnly(boolean)]), `ticks per second N` with a clock in ticks
/// ([Engine.Builder#ticksPerSecond(int)]), `no module state` without module state
/// ([Engine.Builder#moduleState(boolean)]), `no global declarations` refusing `global` declarations
/// ([Engine.Builder#globalDeclarations(boolean)]), and `restrict imports PREFIX to A, B` with an import rule
/// ([Engine.Builder#restrictImports(String, String...)]).
///
/// @param builtInRandom whether the engine has the built-in random generator
/// @param exposedMembersOnly whether scripts see only exposed members
/// @param ticksPerSecond the ticks per second of its clock, 0 for a clock in seconds
/// @param moduleState whether modules may declare top-level variables and coroutine functions
/// @param globalDeclarations whether modules may declare with `export global`
/// @param importRules the import rules, by module prefix
record EngineOptions(
        boolean builtInRandom,
        boolean exposedMembersOnly,
        int ticksPerSecond,
        boolean moduleState,
        boolean globalDeclarations,
        Map<String, List<String>> importRules) {

    /// The options of the standard engines.
    static final EngineOptions DEFAULT = new EngineOptions(true, false, 0, true, true, Map.of());

    private static final Pattern TICKS = Pattern.compile("^ticks per second ([1-9][0-9]{0,8})$");

    private static final Pattern IMPORTS = Pattern.compile("^restrict imports (\\S+) to (\\S+(?:, \\S+)*)$");

    EngineOptions {
        importRules = Map.copyOf(importRules);
    }

    /// Returns whether these are the options of the standard engines, which a file with other options does not
    /// share.
    boolean isDefault() {
        return equals(DEFAULT);
    }

    /// Returns these options with the edit `edit`, the text after `setup: engine `, of the directive on line
    /// `line`: `without random`, `exposed members only`, `ticks per second N`, `no module state`, `no global
    /// declarations` or `restrict imports PREFIX to A, B`.
    ///
    /// @throws TestScriptException if the edit is malformed
    EngineOptions with(String edit, int line) {
        var ticks = TICKS.matcher(edit);
        if (ticks.matches()) {
            return new EngineOptions(
                    builtInRandom,
                    exposedMembersOnly,
                    Integer.parseInt(ticks.group(1)),
                    moduleState,
                    globalDeclarations,
                    importRules);
        }
        var imports = IMPORTS.matcher(edit);
        if (imports.matches()) {
            var rules = new HashMap<>(importRules);
            rules.put(imports.group(1), Arrays.asList(imports.group(2).split(", ")));
            return new EngineOptions(
                    builtInRandom, exposedMembersOnly, ticksPerSecond, moduleState, globalDeclarations, rules);
        }
        return switch (edit) {
            case "without random" ->
                new EngineOptions(
                        false, exposedMembersOnly, ticksPerSecond, moduleState, globalDeclarations, importRules);
            case "exposed members only" ->
                new EngineOptions(builtInRandom, true, ticksPerSecond, moduleState, globalDeclarations, importRules);
            case "no module state" ->
                new EngineOptions(
                        builtInRandom, exposedMembersOnly, ticksPerSecond, false, globalDeclarations, importRules);
            case "no global declarations" ->
                new EngineOptions(builtInRandom, exposedMembersOnly, ticksPerSecond, moduleState, false, importRules);
            default ->
                throw new TestScriptException("line " + line + ": an engine directive is // setup: engine without "
                        + "random, exposed members only, ticks per second N, no module state, no global declarations"
                        + " or restrict imports PREFIX to A, B: " + edit);
        };
    }
}
