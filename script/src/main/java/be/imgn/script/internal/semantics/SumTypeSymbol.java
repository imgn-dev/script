package be.imgn.script.internal.semantics;

import be.imgn.script.internal.syntax.SourceSpan;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// A sum type's declaration (milestone 4 design 2.1). Compared by identity: two declarations are two types, even
/// with the same name and variants (design 9).
///
/// Its variants are defined once, after the symbol is created, so that every type of a module can exist before the
/// types of fields that refer to one another are resolved. Its name is a top-level name of its module (design 2.1); its
/// variants are
/// reached through it (`Outcome.Hit`).
public final class SumTypeSymbol implements TypeSymbol {

    private final String name;
    private final TypeOrigin origin;
    private final SourceSpan span;
    private @Nullable List<VariantSymbol> variants;
    private @Nullable List<FunctionSymbol> methods;
    private @Nullable List<OperatorDefinition> operators;

    /// Creates a sum type whose variants are not defined yet.
    ///
    /// @param name the sum type's name
    /// @param origin where it is declared
    /// @param span the span of its declaration's name
    public SumTypeSymbol(String name, TypeOrigin origin, SourceSpan span) {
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
        return "an enum";
    }

    @Override
    public Type type() {
        return new SumType(this);
    }

    /// Returns the variants in declaration order, which is the order of their tags.
    ///
    /// @throws IllegalStateException if they are not defined yet
    public List<VariantSymbol> variants() {
        var defined = variants;
        if (defined == null) {
            throw new IllegalStateException("the variants of '" + name + "' are not defined yet");
        }
        return defined;
    }

    /// Defines the variants, in declaration order.
    ///
    /// @throws IllegalStateException if they are already defined
    public void defineVariants(List<VariantSymbol> definedVariants) {
        if (variants != null) {
            throw new IllegalStateException("the variants of '" + name + "' are already defined");
        }
        variants = List.copyOf(definedVariants);
    }

    /// Returns the variant named `variantName`, or `null` if there is none.
    public @Nullable VariantSymbol variant(String variantName) {
        for (var variant : variants()) {
            if (variant.name().equals(variantName)) {
                return variant;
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
        return "enum " + name;
    }
}
