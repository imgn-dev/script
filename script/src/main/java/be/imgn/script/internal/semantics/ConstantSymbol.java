package be.imgn.script.internal.semantics;

import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.vm.ModuleExport;
import org.jspecify.annotations.Nullable;

/// A constant declared with `const` (design 3.2). Its type and value are set once its initialiser has been folded;
/// until then, and for a constant whose initialiser has an error, it has the error type and no value.
///
/// A constant has no storage: each use becomes a literal of its value, or a [BoundExpression.CompoundConstant].
public final class ConstantSymbol implements Symbol {

    /// Where an imported constant counts as declared: before every use, since its module is installed.
    private static final SourceSpan IMPORTED_DECLARATION = SourceSpan.emptyAt(0);

    private final String name;
    private final SourceSpan declarationSpan;
    private Type type = BuiltinType.ERROR;
    private @Nullable Object value;

    ConstantSymbol(String name, SourceSpan declarationSpan) {
        this.name = name;
        this.declarationSpan = declarationSpan;
    }

    /// Returns the constant another module exports as `export`, as a module importing it sees it: folded,
    /// with its value as the exporting module folded it (milestone 6 design 6.1), and declared before every use.
    static ConstantSymbol imported(ModuleExport.ConstantExport export) {
        var symbol = new ConstantSymbol(export.name(), IMPORTED_DECLARATION);
        symbol.resolve(export.type(), export.value());
        return symbol;
    }

    /// Returns a constant of the error type named `name`, which an import that was reported binds, so that its
    /// uses report nothing more.
    static ConstantSymbol erroneous(String name) {
        return new ConstantSymbol(name, IMPORTED_DECLARATION);
    }

    @Override
    public String name() {
        return name;
    }

    /// Returns the span of the whole declaration: top-level code may use the constant only after its end.
    public SourceSpan declarationSpan() {
        return declarationSpan;
    }

    public Type type() {
        return type;
    }

    /// Returns the folded value (an `Integer`, `Float`, `Boolean` or `String`, or a
    /// [BoundExpression.CompoundConstant] for a struct), or `null` for an erroneous constant.
    public @Nullable Object value() {
        return value;
    }

    void resolve(Type resolvedType, @Nullable Object resolvedValue) {
        this.type = resolvedValue == null ? BuiltinType.ERROR : resolvedType;
        this.value = resolvedValue;
    }

    @Override
    public String toString() {
        return "const " + name + ": " + type.displayName();
    }
}
