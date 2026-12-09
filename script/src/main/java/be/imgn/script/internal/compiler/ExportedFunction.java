package be.imgn.script.internal.compiler;

import be.imgn.script.internal.semantics.Type;
import java.util.List;

/// An exported function of a compiled module, as the host calls it (design 5.1): its parameters' names and types,
/// whose nullness its JVM method type does not carry (milestone 3 design 1.3).
///
/// @param name the function's name
/// @param parameterNames the names of its parameters, in order
/// @param parameterTypes the types of its parameters, in order
/// @param returnType its return type; the unit type for a function without a value
public record ExportedFunction(String name, List<String> parameterNames, List<Type> parameterTypes, Type returnType) {

    public ExportedFunction {
        parameterNames = List.copyOf(parameterNames);
        parameterTypes = List.copyOf(parameterTypes);
    }
}
