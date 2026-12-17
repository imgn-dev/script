package be.imgn.script.internal.runtime;

import be.imgn.script.ScriptFunction;
import org.jspecify.annotations.Nullable;

/// Where the host enters a VM ([HostEntry]): the name timing gives the entry point (milestone 9 design 4.1), and the
/// module whose code it runs, to which a metered VM grants the call's budget (milestone 8 design TR2) and which
/// timing charges (design 4.2).
///
/// @param name the entry point's name, from a fixed vocabulary: `function combat.update`, `initializer combat`,
///     `event entity.hit`, `tick`, `snippet`, `console combat`, `console`
/// @param owner the module whose code the entry runs, `null` for none
/// @param function the script function the entry runs, which a trap leaving it names as its entry point
///     ([be.imgn.script.ScriptTrap#entryPoint()]); `null` for a raise or a tick, whose dispatch names the handler
///     or the coroutine instead
record EntryPoint(
        String name, @Nullable String owner, @Nullable ScriptFunction function) {

    /// How a trap names the function of a snippet: its module and its name.
    private static final ScriptFunction SNIPPET_FUNCTION =
            new ScriptFunction(ScriptFunction.Kind.SNIPPET, ScriptStacks.SNIPPET_NAME, ScriptStacks.SNIPPET_NAME);

    /// Returns the entry point of the exported function `function` of the module `module`.
    static EntryPoint function(String module, String function) {
        return new EntryPoint(
                "function " + module + "." + function,
                module,
                new ScriptFunction(ScriptFunction.Kind.FUNCTION, module, function));
    }

    /// Returns the entry point of the initialiser of the module `module`, or of one of its variables.
    static EntryPoint initializer(String module) {
        return new EntryPoint(
                "initializer " + module,
                module,
                new ScriptFunction(ScriptFunction.Kind.INITIALIZER, module, ScriptStacks.INITIALIZER_FUNCTION_NAME));
    }

    /// Returns the entry point of a host raise of the event `path`, whose code belongs to no module until a handler
    /// runs.
    static EntryPoint event(String path) {
        return new EntryPoint("event " + path, null, null);
    }

    /// Returns the entry point of every tick of the VM's coroutines (milestone 10 design 7.1), whose code belongs
    /// to no module until a coroutine resumes.
    static EntryPoint tick() {
        return new EntryPoint("tick", null, null);
    }

    /// Returns the entry point of every global-scope snippet, together: entries per text would grow without bound.
    static EntryPoint snippet() {
        return new EntryPoint("snippet", null, SNIPPET_FUNCTION);
    }

    /// Returns the entry point of the console's snippets in the scope of the module `module`, and of its typed
    /// evaluations there (milestone 9 design 5.1): they run as the module's code, which gets the call's budget.
    static EntryPoint console(String module) {
        return new EntryPoint("console " + module, module, SNIPPET_FUNCTION);
    }

    /// Returns the entry point of the console's snippets in the global scope, together, as for [#snippet()].
    static EntryPoint console() {
        return new EntryPoint("console", null, SNIPPET_FUNCTION);
    }

    /// Returns the name of the entry point of a transaction.
    static String transactionName() {
        return "transaction";
    }

    /// Returns the name of the entry point of a Java callback of the function `function`, as inspection names it.
    static String callbackName(String function) {
        return "callback " + function;
    }
}
