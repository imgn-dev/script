package be.imgn.script.internal.semantics;

import java.util.List;

/// A function of the bound tree.
///
/// @param symbol the function
/// @param parameters its parameters, in order
/// @param body its body
public record BoundFunction(FunctionSymbol symbol, List<LocalVariable> parameters, BoundBlock body) {

    public BoundFunction {
        parameters = List.copyOf(parameters);
    }
}
