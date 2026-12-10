package be.imgn.script.internal.semantics;

import be.imgn.script.internal.syntax.SourceSpan;
import org.jspecify.annotations.Nullable;

/// A field of a struct or of a sum type's variant (milestone 4 design 1.1, 2.1). The fields of a positional variant
/// are named by their position: `0`, `1`, ... Compared by identity, as every declaration is.
///
/// A field declared with a default gets its value when [ConstantResolution] folds it (design 1.8): until then, and
/// for a default with an error, it has none.
public final class FieldSymbol {

    private final String name;
    private final Type type;
    private final SourceSpan span;
    private final boolean hasDefault;
    private boolean defaultBound;
    private @Nullable BoundExpression defaultValue;

    /// Creates a field without a default.
    ///
    /// @param name the field's name
    /// @param type its type
    /// @param span the span of its declaration
    public FieldSymbol(String name, Type type, SourceSpan span) {
        this(name, type, span, false);
    }

    /// Creates a field.
    ///
    /// @param name the field's name
    /// @param type its type
    /// @param span the span of its declaration
    /// @param hasDefault whether it is declared with a default, which is bound later
    public FieldSymbol(String name, Type type, SourceSpan span, boolean hasDefault) {
        this.name = name;
        this.type = type;
        this.span = span;
        this.hasDefault = hasDefault;
    }

    public String name() {
        return name;
    }

    public Type type() {
        return type;
    }

    public SourceSpan span() {
        return span;
    }

    /// Returns whether the field is declared with a default.
    public boolean hasDefault() {
        return hasDefault;
    }

    /// Returns whether the default has been bound, with or without an error.
    public boolean defaultBound() {
        return defaultBound;
    }

    /// Returns the folded default, a [BoundExpression.Literal] (a `null` literal for `null`) or a
    /// [BoundExpression.CompoundConstant]; or `null` without a default, before it is bound, and for a default with
    /// an error.
    public @Nullable BoundExpression defaultValue() {
        return defaultValue;
    }

    /// Records the bound default: its folded value, or `null` after its error was reported.
    void resolveDefault(@Nullable BoundExpression value) {
        if (!hasDefault || defaultBound) {
            throw new IllegalStateException("the default of '" + name + "' cannot be resolved");
        }
        defaultBound = true;
        defaultValue = value;
    }

    @Override
    public String toString() {
        return name + ": " + type.displayName();
    }
}
