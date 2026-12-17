package be.imgn.script.internal.compiler;

import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.runtime.ScriptStacks;
import be.imgn.script.internal.semantics.Type;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// An exported function of a compiled module, as the host calls it (design 5.1): its parameters' names and
/// types, whose nullness its JVM method type does not carry (milestone 3 design 1.3), the first of its types
/// that the typed paths cannot pass or receive (milestone 4 design 8.3), and the first that the host cannot
/// pass or receive at all (design 5.19).
///
/// A function whose compound types are all structs with a primary record is **bridged**: its module class has a
/// host bridge `f$host`, which takes and returns the primary records in place of the structs' scalars, and
/// whose JVM type names them. A function with no compound type is called through its own method.
///
/// @param name the function's name
/// @param parameterNames the names of its parameters, in order
/// @param parameterTypes the types of its parameters, in order
/// @param returnType its return type; the unit type for a function without a value
/// @param typeWithoutRecord the first type of its signature, in parameter order, then its result, that is a
///     collection, a function type or a compound type other than a struct with a primary record, which the host
///     passes and receives through conversions (design 5.19) if it can at all, or `Coroutine` for a coroutine
///     function, which only script code starts; `null` if it has none
/// @param typeThatCannotCross the first type of its signature, in parameter order, then its result, that the
///     host can neither pass nor receive, even converted (design 5.19), which makes the function impossible to
///     call from the host, or `Coroutine` for a coroutine function; `null` if it has none
public record ExportedFunction(
        String name,
        List<String> parameterNames,
        List<Type> parameterTypes,
        Type returnType,
        @Nullable Type typeWithoutRecord,
        @Nullable Type typeThatCannotCross) {

    public ExportedFunction {
        parameterNames = List.copyOf(parameterNames);
        parameterTypes = List.copyOf(parameterTypes);
    }

    /// Returns whether the host calls the function through its host bridge: it has a compound type, and each of
    /// them is a struct with a primary record.
    public boolean bridged() {
        if (typeWithoutRecord != null) {
            return false;
        }
        for (var type : parameterTypes) {
            if (Layouts.isCompound(type)) {
                return true;
            }
        }
        return Layouts.isCompound(returnType);
    }

    /// Returns the name of the method of the module class that the host calls: the function's own, or its host
    /// bridge's.
    public String methodName() {
        return bridged() ? name + ScriptStacks.HOST_BRIDGE_SUFFIX : name;
    }
}
