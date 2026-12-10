package be.imgn.script.internal.semantics;

import be.imgn.script.internal.syntax.SourceSpan;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// A type declared by a module or built into the language, with its methods (milestone 4 design 1.5). Compared by
/// identity, as every declaration is.
public sealed interface TypeSymbol permits StructSymbol, SumTypeSymbol {

    String name();

    TypeOrigin origin();

    /// Returns the span of its declaration's name.
    SourceSpan span();

    /// Returns the methods in declaration order.
    ///
    /// @throws IllegalStateException if they are not defined yet
    List<FunctionSymbol> methods();

    /// Returns the method named `methodName`, or `null` if there is none.
    default @Nullable FunctionSymbol method(String methodName) {
        for (var method : methods()) {
            if (method.name().equals(methodName)) {
                return method;
            }
        }
        return null;
    }
}
