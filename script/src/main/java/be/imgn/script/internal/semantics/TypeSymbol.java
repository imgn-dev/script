package be.imgn.script.internal.semantics;

import be.imgn.script.internal.syntax.SourceSpan;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// A type declared by a module or built into the language, with its methods and operator definitions (milestone 4
/// design 1.5, 5). Compared by
/// identity, as every declaration is. The name of a type a module declares is a top-level name of the module (design
/// 1.1, 2.1).
public sealed interface TypeSymbol extends Symbol permits StructSymbol, SumTypeSymbol {

    @Override
    String name();

    TypeOrigin origin();

    /// Returns the span of its declaration's name.
    SourceSpan span();

    /// Returns how diagnostics describe it: `a struct` or `an enum`, as in `'Point' is a struct, not a value`.
    String description();

    /// Returns how diagnostics name it: its name, or `combat.Damage` for a type of another module than the one
    /// being compiled ([CompilingModule]).
    default String displayName() {
        return origin() instanceof TypeOrigin.ModuleOrigin(var module) && CompilingModule.isOtherThan(module)
                ? module + "." + name()
                : name();
    }

    /// Returns the type of its values.
    Type type();

    /// Returns the methods in declaration order.
    ///
    /// @throws IllegalStateException if they are not defined yet
    List<FunctionSymbol> methods();

    /// Defines the methods, in declaration order.
    ///
    /// @throws IllegalStateException if they are already defined
    void defineMethods(List<FunctionSymbol> definedMethods);

    /// Returns the operator definitions in declaration order, malformed ones included (milestone 4 design 5).
    ///
    /// @throws IllegalStateException if they are not defined yet
    List<OperatorDefinition> operators();

    /// Defines the operator definitions, in declaration order.
    ///
    /// @throws IllegalStateException if they are already defined
    void defineOperators(List<OperatorDefinition> definedOperators);

    /// Returns the method named `methodName`, or `null` if there is none.
    default @Nullable FunctionSymbol method(String methodName) {
        for (var method : methods()) {
            if (method.name().equals(methodName)) {
                return method;
            }
        }
        return null;
    }

    /// Returns the declaration of `type` when it is a struct or a sum type, or `null` for any other type.
    static @Nullable TypeSymbol of(Type type) {
        return switch (type) {
            case StructType(var symbol) -> symbol;
            case SumType(var symbol) -> symbol;
            default -> null;
        };
    }
}
