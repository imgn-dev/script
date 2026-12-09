package be.imgn.script.internal.semantics;

import be.imgn.script.internal.syntax.SourceSpan;
import java.util.List;

/// A function declared by the module (design 4). Compared by identity, like every symbol.
///
/// A function whose header had a syntax error has an unknown signature: its calls are not checked, and have the error
/// type, so that they report nothing more.
public final class FunctionSymbol implements Symbol {

    private final String name;
    private final List<ScriptType> parameterTypes;
    private final ScriptType returnType;
    private final boolean exported;
    private final boolean signatureKnown;
    private final SourceSpan nameSpan;

    /// Creates a function symbol; `returnType` is [BuiltinType#UNIT] for a function that returns no value.
    public FunctionSymbol(
            String name,
            List<ScriptType> parameterTypes,
            ScriptType returnType,
            boolean exported,
            boolean signatureKnown,
            SourceSpan nameSpan) {
        this.name = name;
        this.parameterTypes = List.copyOf(parameterTypes);
        this.returnType = returnType;
        this.exported = exported;
        this.signatureKnown = signatureKnown;
        this.nameSpan = nameSpan;
    }

    @Override
    public String name() {
        return name;
    }

    public List<ScriptType> parameterTypes() {
        return parameterTypes;
    }

    public ScriptType returnType() {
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

    @Override
    public String toString() {
        return "fn " + name;
    }
}
