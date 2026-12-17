package be.imgn.script.internal.runtime;

import be.imgn.script.ScriptFunction;
import java.util.ArrayList;
import java.util.Collections;
import org.jspecify.annotations.Nullable;

/// The identity of a function a value can denote (milestone 6 design 1.6): what the VM keys its function slots
/// by, and what a restore or a reload binds saved values with (milestone 7 design 7.2). A named function is its
/// module and name, a declared handler its module and `on` with the event's path and its ordinal, a lambda its
/// module, its enclosing function's identity, its ordinal among the lambdas written directly in that body and
/// its fingerprint, and a value taken through a global path the path.
///
/// @param module the module that defines the function; for a global path, `global`
/// @param kind what kind of function it is
/// @param name how a stack frame names this part of the identity: the function's name (`update`,
///     `Money.dollars`, `<module initialiser>`), an operator's followed by its parameter types, which tell a
///     type's definitions of one operator apart (`Money.operator +(Money,Money)`), `on entityHit`, `<lambda>`
///     or the global path
/// @param enclosing the identity of the function whose body contains a lambda directly; `null` for any other
///     kind
/// @param ordinal the lambda's or handler's ordinal; 0 for a named function or a path
/// @param fingerprint the lambda's fingerprint (design 1.6); 0 for any other kind
public record FunctionIdentity(
        String module, Kind kind, String name, @Nullable FunctionIdentity enclosing, int ordinal, long fingerprint) {

    /// The module of the identity of a function taken through a global path.
    public static final String GLOBAL_MODULE = "global";

    /// How a stack frame names a lambda.
    public static final String LAMBDA_NAME = "<lambda>";

    /// Returns the identity of the named function `name` of module `module`.
    public static FunctionIdentity function(String module, String name) {
        return new FunctionIdentity(module, Kind.FUNCTION, name, null, 0, 0);
    }

    /// Returns the identity of the resume slot of the coroutine function `name` of module `module` (milestone 10
    /// design 4.1): a frame names it as the function.
    public static FunctionIdentity coroutine(String module, String name) {
        return new FunctionIdentity(module, Kind.COROUTINE, name, null, 0, 0);
    }

    /// Returns the identity of the function taken through the published global path `path` (design 1.6): its
    /// module is `global`, a keyword, so that no module has it.
    public static FunctionIdentity globalPath(String path) {
        return new FunctionIdentity(GLOBAL_MODULE, Kind.GLOBAL_PATH, path, null, 0, 0);
    }

    /// Returns the identity of the declared handler of ordinal `ordinal` of the event `eventPath` in the module
    /// `module` (design 9.2): a frame names it `on` and the event's path.
    public static FunctionIdentity handler(String module, String eventPath, int ordinal) {
        return new FunctionIdentity(
                module, Kind.HANDLER, ScriptStacks.HANDLER_NAME_PREFIX + eventPath, null, ordinal, 0);
    }

    /// Returns the identity of the lambda of ordinal `ordinal` and fingerprint `fingerprint` written directly
    /// in the body of the function `enclosing`, in that function's module.
    public static FunctionIdentity lambda(FunctionIdentity enclosing, int ordinal, long fingerprint) {
        return new FunctionIdentity(enclosing.module(), Kind.LAMBDA, LAMBDA_NAME, enclosing, ordinal, fingerprint);
    }

    /// Returns how a stack frame and a check name the function: the names of its enclosing functions, outermost
    /// first, and its own, joined by `.`, as in `update.<lambda>.<lambda>`.
    public String displayText() {
        var names = new ArrayList<String>();
        for (@Nullable FunctionIdentity part = this; part != null; part = part.enclosing()) {
            names.add(part.name());
        }
        Collections.reverse(names);
        return String.join(".", names);
    }

    /// Returns the function as a trap names it ([be.imgn.script.ScriptTrap#entryPoint()]): its kind, its module
    /// and [#displayText()]. A value taken through a global path is a function of the module `global`, named
    /// after the path.
    public ScriptFunction scriptFunction() {
        var functionKind = switch (kind) {
            case FUNCTION, GLOBAL_PATH ->
                name.equals(ScriptStacks.INITIALIZER_FUNCTION_NAME)
                        ? ScriptFunction.Kind.INITIALIZER
                        : ScriptFunction.Kind.FUNCTION;
            case HANDLER -> ScriptFunction.Kind.HANDLER;
            case LAMBDA -> ScriptFunction.Kind.LAMBDA;
            case COROUTINE -> ScriptFunction.Kind.COROUTINE;
        };
        return new ScriptFunction(functionKind, module, displayText());
    }

    /// The kinds of functions a value can denote.
    public enum Kind {
        /// A function, method or operator declared by name, or the module initialiser as an enclosing function.
        FUNCTION,
        /// A declared event handler (design 9.2).
        HANDLER,
        /// A lambda (design 1.2).
        LAMBDA,
        /// A function taken through a published global path (design 1.4, 7.2).
        GLOBAL_PATH,
        /// The resume method of a coroutine function, whose slot a coroutine's frame holds (milestone 10 design
        /// 4.1).
        COROUTINE
    }
}
