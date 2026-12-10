package be.imgn.script.internal.semantics;

import be.imgn.script.internal.syntax.SourceSpan;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// A function declared by the module (design 4), or a method of one of its types (milestone 4 design 1.5), whose
/// first parameter is `self`, or an operator definition of one of its types (design 5), named as
/// [OverloadableOperator] says. Compared by identity, like every symbol.
///
/// A function whose header had a syntax error has an unknown signature: its calls are not checked, and have the error
/// type, so that they report nothing more.
public final class FunctionSymbol implements Symbol {

    private final String name;
    private final List<Type> parameterTypes;
    private final Type returnType;
    private final boolean exported;
    private final boolean signatureKnown;
    private final SourceSpan nameSpan;
    private final @Nullable TypeSymbol owner;

    /// Creates the symbol of a function of the module; `returnType` is [BuiltinType#UNIT] for a function that
    /// returns no value.
    public FunctionSymbol(
            String name,
            List<Type> parameterTypes,
            Type returnType,
            boolean exported,
            boolean signatureKnown,
            SourceSpan nameSpan) {
        this(name, parameterTypes, returnType, exported, signatureKnown, nameSpan, null);
    }

    /// Creates the symbol of a function, or of a method of `owner`, whose parameter types start with the type of
    /// `self`; `returnType` is [BuiltinType#UNIT] for a function that returns no value.
    public FunctionSymbol(
            String name,
            List<Type> parameterTypes,
            Type returnType,
            boolean exported,
            boolean signatureKnown,
            SourceSpan nameSpan,
            @Nullable TypeSymbol owner) {
        this.name = name;
        this.parameterTypes = List.copyOf(parameterTypes);
        this.returnType = returnType;
        this.exported = exported;
        this.signatureKnown = signatureKnown;
        this.nameSpan = nameSpan;
        this.owner = owner;
    }

    @Override
    public String name() {
        return name;
    }

    public List<Type> parameterTypes() {
        return parameterTypes;
    }

    public Type returnType() {
        return returnType;
    }

    public boolean exported() {
        return exported;
    }

    public boolean signatureKnown() {
        return signatureKnown;
    }

    public SourceSpan nameSpan() {
        return nameSpan;
    }

    /// Returns the type whose method this is, or `null` for a function of the module.
    public @Nullable TypeSymbol owner() {
        return owner;
    }

    /// Returns how diagnostics name it without its type: its name, or `operator +` for an operator.
    public String displayName() {
        return owner == null ? name : OverloadableOperator.displayNameOf(name);
    }

    /// Returns how diagnostics and stack traces name it: `dollars` for a function, `Money.dollars` for a method,
    /// `Money.operator +` for an operator.
    public String qualifiedName() {
        var type = owner;
        return type == null ? name : type.name() + "." + displayName();
    }

    @Override
    public String toString() {
        return "fn " + qualifiedName();
    }
}
