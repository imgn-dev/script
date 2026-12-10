package be.imgn.script.internal.semantics;

import be.imgn.script.internal.syntax.SourceSpan;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// A struct type's declaration (milestone 4 design 1.1). Compared by identity: two declarations are two types, even
/// with the same name and fields (design 9).
///
/// Its fields are defined once, after the symbol is created, so that every type of a module can exist before the
/// types of fields that refer to one another are resolved. Its name is a top-level name of its module (design 1.1).
public final class StructSymbol implements TypeSymbol {

    private final String name;
    private final TypeOrigin origin;
    private final SourceSpan span;
    private @Nullable List<FieldSymbol> fields;
    private @Nullable List<FunctionSymbol> methods;
    private @Nullable List<OperatorDefinition> operators;

    /// Creates a struct whose fields are not defined yet.
    ///
    /// @param name the struct's name
    /// @param origin where it is declared
    /// @param span the span of its declaration's name
    public StructSymbol(String name, TypeOrigin origin, SourceSpan span) {
        this.name = name;
        this.origin = origin;
        this.span = span;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public TypeOrigin origin() {
        return origin;
    }

    @Override
    public SourceSpan span() {
        return span;
    }

    @Override
    public String description() {
        return "a struct";
    }

    @Override
    public Type type() {
        return new StructType(this);
    }

    /// Returns the fields in declaration order.
    ///
    /// @throws IllegalStateException if they are not defined yet
    public List<FieldSymbol> fields() {
        var defined = fields;
        if (defined == null) {
            throw new IllegalStateException("the fields of '" + name + "' are not defined yet");
        }
        return defined;
    }

    /// Defines the fields, in declaration order.
    ///
    /// @throws IllegalStateException if they are already defined
    public void defineFields(List<FieldSymbol> definedFields) {
        if (fields != null) {
            throw new IllegalStateException("the fields of '" + name + "' are already defined");
        }
        fields = List.copyOf(definedFields);
    }

    /// Returns the field named `fieldName`, or `null` if there is none.
    public @Nullable FieldSymbol field(String fieldName) {
        for (var field : fields()) {
            if (field.name().equals(fieldName)) {
                return field;
            }
        }
        return null;
    }

    @Override
    public List<FunctionSymbol> methods() {
        var defined = methods;
        if (defined == null) {
            throw new IllegalStateException("the methods of '" + name + "' are not defined yet");
        }
        return defined;
    }

    @Override
    public void defineMethods(List<FunctionSymbol> definedMethods) {
        if (methods != null) {
            throw new IllegalStateException("the methods of '" + name + "' are already defined");
        }
        methods = List.copyOf(definedMethods);
    }

    @Override
    public List<OperatorDefinition> operators() {
        var defined = operators;
        if (defined == null) {
            throw new IllegalStateException("the operators of '" + name + "' are not defined yet");
        }
        return defined;
    }

    @Override
    public void defineOperators(List<OperatorDefinition> definedOperators) {
        if (operators != null) {
            throw new IllegalStateException("the operators of '" + name + "' are already defined");
        }
        operators = List.copyOf(definedOperators);
    }

    @Override
    public String toString() {
        return "struct " + name;
    }
}
