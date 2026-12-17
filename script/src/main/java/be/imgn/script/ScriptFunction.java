package be.imgn.script;

import static java.util.Objects.requireNonNull;

/// A function of a script, as a [ScriptTrap] names the code at fault: its kind, its module and its name, as a script
/// stack frame names it ([ScriptStackFrame#functionName()]). Two values are equal exactly when the three are, so a
/// host can count traps per function or per entry point in a map.
///
/// The names, by kind: `attack`, `Point.length` or `Money.operator +` for a function, a method or an operator;
/// `update.<lambda>` for a lambda, after the function it is written in; `on entity.hit` for a declared handler of
/// the event `entity.hit`, the same for every handler of that event in its module; `patrol` for a coroutine
/// function; `<module initialiser>` for a module's top-level statements and its variables' initialisers; and
/// `<snippet>` for a snippet or a console line, whose module is `<snippet>`.
///
/// @param kind what kind of function it is
/// @param moduleName the module that defines it, its whole dotted name (`monsters.skeleton`), or `<snippet>`
/// @param name its name, as a stack frame names it
/// @since 0.1.0
public record ScriptFunction(Kind kind, String moduleName, String name) {

    /// Creates a script function.
    ///
    /// @throws NullPointerException if an argument is `null`
    /// @since 0.1.0
    public ScriptFunction {
        requireNonNull(kind, "kind");
        requireNonNull(moduleName, "moduleName");
        requireNonNull(name, "name");
    }

    /// Returns the function as `moduleName.name`, such as `combat.attack` or `<snippet>.<snippet>`.
    ///
    /// @return a one-line description of this function
    /// @since 0.1.0
    @Override
    public String toString() {
        return moduleName + "." + name;
    }

    /// The kinds of script functions. Later versions may add kinds.
    ///
    /// @since 0.1.0
    public enum Kind {
        /// A function, a method or an operator declared by name.
        ///
        /// @since 0.1.0
        FUNCTION,
        /// A lambda.
        ///
        /// @since 0.1.0
        LAMBDA,
        /// A declared event handler (`on entity.hit(...) { ... }`).
        ///
        /// @since 0.1.0
        HANDLER,
        /// A coroutine function.
        ///
        /// @since 0.1.0
        COROUTINE,
        /// A module's top-level statements and the initialisers of its variables.
        ///
        /// @since 0.1.0
        INITIALIZER,
        /// A snippet, or a line of the console.
        ///
        /// @since 0.1.0
        SNIPPET
    }
}
