package be.imgn.script.internal.semantics;

import be.imgn.script.internal.syntax.SourceSpan;
import org.jspecify.annotations.Nullable;

/// A module variable: a top-level `let` or `var` (design 2.1), whose state lives in a cell of the VM; or a variable
/// another module exports, which this module reads through that module's cell and never changes (milestone 6
/// design 6.1, 6.6).
///
/// Every module variable is declared before any top-level code is bound, so that a use before the declaration finds it
/// and is reported as such (E0225); its type is fixed when its declaration is bound, from the annotation or the
/// initialiser. Until then, and for a declaration whose type cannot be computed, it has the error type. Functions are
/// bound after every declaration, so they see the fixed type.
public final class ModuleVariableSymbol implements Symbol {

    /// Where an imported variable counts as declared: before every use, since its module is installed.
    private static final SourceSpan IMPORTED_DECLARATION = SourceSpan.emptyAt(0);

    private final String name;
    private final boolean mutable;
    private final SourceSpan declarationSpan;
    private final @Nullable String importedFrom;
    private Type type = BuiltinType.ERROR;

    ModuleVariableSymbol(String name, boolean mutable, SourceSpan declarationSpan) {
        this(name, mutable, declarationSpan, null);
    }

    private ModuleVariableSymbol(
            String name, boolean mutable, SourceSpan declarationSpan, @Nullable String importedFrom) {
        this.name = name;
        this.mutable = mutable;
        this.declarationSpan = declarationSpan;
        this.importedFrom = importedFrom;
    }

    /// Returns a module variable of the scalar type `type`, which lowering creates for one scalar of the compound
    /// module variable `compound` (milestone 4 design 7.6): `name` joins the variable's name and the scalar's path,
    /// such as `player$position$x`; it is mutable, declared and imported as `compound` is.
    public static ModuleVariableSymbol scalar(String name, Type type, ModuleVariableSymbol compound) {
        var symbol = new ModuleVariableSymbol(name, compound.mutable, compound.declarationSpan, compound.importedFrom);
        symbol.resolve(type);
        return symbol;
    }

    /// Returns the variable `name` of type `type` that the module `moduleName` exports, as a module importing it
    /// sees it: `mutable` if it was declared with `var`, so that its own module may change it.
    static ModuleVariableSymbol imported(String moduleName, String name, boolean mutable, Type type) {
        var symbol = new ModuleVariableSymbol(name, mutable, IMPORTED_DECLARATION, moduleName);
        symbol.resolve(type);
        return symbol;
    }

    @Override
    public String name() {
        return name;
    }

    public Type type() {
        return type;
    }

    /// Returns whether the variable was declared with `var`, so that its own module can assign it, and a call
    /// can change it.
    public boolean mutable() {
        return mutable;
    }

    /// Returns the module that declares the variable when another module exports it to this one, which only
    /// reads it (E0240); `null` for a variable of this module.
    public @Nullable String importedFrom() {
        return importedFrom;
    }

    /// Returns whether this module may assign the variable or change its value in place: it declares it with
    /// `var`.
    public boolean assignable() {
        return mutable && importedFrom == null;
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
        var prefix = importedFrom == null ? "" : importedFrom + ".";
        return (mutable ? "var " : "let ") + prefix + name + ": " + type.displayName();
    }
}
