package be.imgn.script.internal.semantics;

import java.util.List;
import org.jspecify.annotations.Nullable;

/// A function of the bound tree.
///
/// @param symbol the function
/// @param parameters its parameters, in order
/// @param body its body
/// @param frame the frame of a lowered coroutine function (milestone 10 design 4.2); `null` for any other function,
///     and before lowering
public record BoundFunction(
        FunctionSymbol symbol,
        List<LocalVariable> parameters,
        BoundBlock body,
        @Nullable CoroutineFrameLayout frame) {

    public BoundFunction {
        parameters = List.copyOf(parameters);
    }

    /// Creates a function that is not a lowered coroutine function.
    public BoundFunction(FunctionSymbol symbol, List<LocalVariable> parameters, BoundBlock body) {
        this(symbol, parameters, body, null);
    }
}
