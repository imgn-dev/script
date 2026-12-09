package be.imgn.script.internal.runtime;

import be.imgn.script.ScriptType;
import java.lang.reflect.Method;

/// The rules for the host interfaces of snippet handles (milestone 2 design 6.3): a host interface ([HostInterfaces])
/// whose method takes no parameters and returns `int`, `float`, `boolean`, `String` or `void`, which states the
/// result the snippet must produce.
public final class SnippetInterfaces {

    private SnippetInterfaces() {}

    /// Returns the type of the result a snippet called through `functionalInterface` must produce; [ScriptType#VOID]
    /// for none.
    ///
    /// @throws IllegalArgumentException if `functionalInterface` is not a host interface, or its method takes
    ///     parameters or returns a type with no script type
    public static ScriptType resultTypeOf(Class<?> functionalInterface) {
        var method = HostInterfaces.functionalMethod(functionalInterface);
        if (method.getParameterCount() != 0) {
            throw notASnippetInterface(functionalInterface, method, "it takes parameters");
        }
        if (!HostTypes.hasScriptType(method.getReturnType())) {
            throw notASnippetInterface(
                    functionalInterface,
                    method,
                    "its return type " + method.getReturnType().getTypeName() + " has no script type: "
                            + HostTypes.MAPPED_TYPES);
        }
        return HostTypes.fromClass(method.getReturnType());
    }

    private static IllegalArgumentException notASnippetInterface(
            Class<?> functionalInterface, Method method, String reason) {
        return new IllegalArgumentException("cannot call a snippet through " + functionalInterface.getName()
                + ": its method " + method.getName() + " must take no parameters and return a script type, but "
                + reason);
    }
}
