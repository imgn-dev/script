package be.imgn.script.internal.semantics;

import be.imgn.script.internal.syntax.SourceSpan;

/// A module variable: a top-level `let` or `var` (design 2.1), whose state lives in a cell of the VM.
///
/// Every module variable is declared before any top-level code is bound, so that a use before the declaration finds it
/// and is reported as such (E0225); its type is fixed when its declaration is bound, from the annotation or the
/// initialiser. Until then, and for a declaration whose type cannot be computed, it has the error type. Functions are
/// bound after every declaration, so they see the fixed type.
public final class ModuleVariableSymbol implements Symbol {

    private final String name;
    private final boolean mutable;
    private final SourceSpan declarationSpan;
    private Type type = BuiltinType.ERROR;

    ModuleVariableSymbol(String name, boolean mutable, SourceSpan declarationSpan) {
        this.name = name;
        this.mutable = mutable;
        this.declarationSpan = declarationSpan;
    }

    @Override
    public String name() {
        return name;
    }

    public Type type() {
        return type;
    }

    /// Returns whether the variable was declared with `var`, and so can be assigned.
    public boolean mutable() {
        return mutable;
    }

    /// Returns the span of the whole declaration: top-level code may use the variable only after its end.
    public SourceSpan declarationSpan() {
        return declarationSpan;
    }

    void resolve(Type resolvedType) {
        this.type = resolvedType;
    }

    @Override
    public String toString() {
        return (mutable ? "var " : "let ") + name + ": " + type.displayName();
    }
}
