package be.imgn.script.internal.runtime;

import be.imgn.script.ScriptType;
import be.imgn.script.internal.java.JavaClasses;
import java.lang.reflect.Method;

/// The rules for the host interfaces of snippet handles (milestone 2 design 6.3): a host interface ([HostInterfaces])
/// whose method takes no parameters and returns `int`, `long`, `float`, `boolean`, `String`, a class declared on the
/// engine (milestone 3 design 1.3), a record declared or mapped as a struct (milestone 4 design 8.3) or `void`, which
/// states the result the snippet must produce.
public final class SnippetInterfaces {

    private SnippetInterfaces() {}

    /// Returns the type of the result a snippet called through `functionalInterface` must produce, on an engine
    /// whose classes and records are `classes`; [ScriptType#VOID] for none, the non-null type of a declared class,
    /// and the type of a struct record, which names the struct received as that record.
    ///
    /// @throws IllegalArgumentException if `functionalInterface` is not a host interface, or its method takes
    ///     parameters or returns a type with no script type
    public static ScriptType resultTypeOf(Class<?> functionalInterface, JavaClasses classes) {
        var method = HostInterfaces.functionalMethod(functionalInterface, classes.lookups());
        if (method.getParameterCount() != 0) {
            throw notASnippetInterface(functionalInterface, method, "it takes parameters");
        }
        var returnType = method.getReturnType();
        if (classes.structRecords().of(returnType).isPresent()) {
            return ScriptType.of(returnType);
        }
        return HostTypes.fromClass(returnType, classes)
                .orElseThrow(() -> notASnippetInterface(
                        functionalInterface,
                        method,
                        "its return type " + returnType.getTypeName() + " has no script type: "
                                + HostTypes.MAPPED_TYPES));
    }

    private static IllegalArgumentException notASnippetInterface(
            Class<?> functionalInterface, Method method, String reason) {
        return new IllegalArgumentException("cannot call a snippet through " + functionalInterface.getName()
                + ": its method " + method.getName() + " must take no parameters and return a script type, but "
                + reason);
    }
}
