package be.imgn.script.internal.semantics;

import be.imgn.script.internal.syntax.SourceSpan;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// A type declared by a module or built into the language, with its methods and operator definitions (milestone 4
/// design 1.5, 5). Compared by
/// identity, as every declaration is. The name of a type a module declares is a top-level name of the module (design
/// 1.1, 2.1).
///
/// Its methods and operator definitions are defined once, after the symbol is created, as a struct's fields and a
/// sum type's variants are.
public abstract sealed class TypeSymbol implements Symbol permits StructSymbol, SumTypeSymbol {

    private final String name;
    private final TypeOrigin origin;
    private final SourceSpan span;
    private @Nullable List<FunctionSymbol> methods;
    private @Nullable List<OperatorDefinition> operators;

    /// Creates a type whose members are not defined yet.
    ///
    /// @param name the type's name
    /// @param origin where it is declared
    /// @param span the span of its declaration's name
    TypeSymbol(String name, TypeOrigin origin, SourceSpan span) {
        this.name = name;
        this.origin = origin;
        this.span = span;
    }

    @Override
    public String name() {
        return name;
    }

    public TypeOrigin origin() {
        return origin;
    }

    /// Returns the span of its declaration's name.
    public SourceSpan span() {
        return span;
    }

    /// Returns how diagnostics describe it: `a struct` or `an enum`, as in `'Point' is a struct, not a value`.
    public abstract String description();

    /// Returns how diagnostics name it: its name, or `combat.Damage` for a type of another module than the one
    /// being compiled ([CompilingModule]).
    public String displayName() {
        return origin instanceof TypeOrigin.ModuleOrigin(var module) && CompilingModule.isOtherThan(module)
                ? module + "." + name
                : name;
    }

    /// Returns the type of its values.
    public abstract Type type();

    /// Returns the methods in declaration order.
    ///
    /// @throws IllegalStateException if they are not defined yet
    public List<FunctionSymbol> methods() {
        var defined = methods;
        if (defined == null) {
            throw new IllegalStateException("the methods of '" + name + "' are not defined yet");
        }
        return defined;
    }

    /// Defines the methods, in declaration order.
    ///
    /// @throws IllegalStateException if they are already defined
    public void defineMethods(List<FunctionSymbol> definedMethods) {
        if (methods != null) {
            throw new IllegalStateException("the methods of '" + name + "' are already defined");
        }
        methods = List.copyOf(definedMethods);
    }

    /// Returns the operator definitions in declaration order, malformed ones included (milestone 4 design 5).
    ///
    /// @throws IllegalStateException if they are not defined yet
    public List<OperatorDefinition> operators() {
        var defined = operators;
        if (defined == null) {
            throw new IllegalStateException("the operators of '" + name + "' are not defined yet");
        }
        return defined;
    }

    /// Defines the operator definitions, in declaration order.
    ///
    /// @throws IllegalStateException if they are already defined
    public void defineOperators(List<OperatorDefinition> definedOperators) {
        if (operators != null) {
            throw new IllegalStateException("the operators of '" + name + "' are already defined");
        }
        operators = List.copyOf(definedOperators);
    }

    /// Returns the method named `methodName`, or `null` if there is none.
    public @Nullable FunctionSymbol method(String methodName) {
        for (var method : methods()) {
            if (method.name().equals(methodName)) {
                return method;
            }
        }
        return null;
    }

    /// Returns the declaration of `type` when it is a struct or a sum type, or `null` for any other type.
    public static @Nullable TypeSymbol of(Type type) {
        return switch (type) {
            case StructType(var symbol) -> symbol;
            case SumType(var symbol) -> symbol;
            default -> null;
        };
    }
}
