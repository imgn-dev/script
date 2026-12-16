package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.syntax.Statement.VariableDeclaration;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

/// Declares and binds module variables (design 2.1). Every module variable is declared before any top-level code is
/// bound, so that a use before its declaration is reported as such; its declaration is bound in source order with the
/// other top-level statements, which fixes its type.
final class ModuleVariableBinder {

    private final BindingContext context;
    private final ExpressionBinder expressions;
    private final IdentityHashMap<VariableDeclaration, ModuleVariableSymbol> symbols = new IdentityHashMap<>();
    private final List<ModuleVariableSymbol> variables = new ArrayList<>();

    ModuleVariableBinder(BindingContext context, ExpressionBinder expressions) {
        this.context = context;
        this.expressions = expressions;
    }

    /// Creates the symbol of a module variable and declares it in the module scope, unless its name cannot be declared
    /// there; its declaration is still bound, so that its initialiser is checked.
    void declare(VariableDeclaration declaration) {
        var symbol = new ModuleVariableSymbol(declaration.name(), declaration.mutable(), declaration.span());
        if (context.checkDeclarable(declaration.name(), declaration.nameSpan())) {
            context.declare(symbol, declaration.nameSpan());
        }
        symbols.put(declaration, symbol);
        variables.add(symbol);
    }

    /// Returns the symbol of `declaration`, a declared module variable.
    ModuleVariableSymbol symbolOf(VariableDeclaration declaration) {
        var symbol = symbols.get(declaration);
        if (symbol == null) {
            throw new IllegalStateException("module variable '" + declaration.name() + "' was not declared");
        }
        return symbol;
    }

    /// Returns the declared module variables, in source order.
    List<ModuleVariableSymbol> variables() {
        return List.copyOf(variables);
    }

    /// Binds the declaration of a declared module variable: its initialiser, then its type. The type of an
    /// initialiser that never completes is not one (E0282): the functions that use the variable are compiled,
    /// though none of them can run before it gets a value, which it never does.
    BoundStatement bind(VariableDeclaration declaration) {
        var symbol = symbolOf(declaration);
        var initializer = expressions.bindInitializer(declaration.initializer(), declaration.type());
        if (initializer.type() == NeverType.NEVER) {
            context.report(
                    DiagnosticCode.NEVER_TYPE_NOT_INFERRED,
                    declaration.initializer().span(),
                    declaration.name());
            symbol.resolve(BuiltinType.ERROR);
            return new BoundStatement.ModuleVariableDeclaration(symbol, initializer.value(), declaration.span());
        }
        symbol.resolve(initializer.type());
        return new BoundStatement.ModuleVariableDeclaration(symbol, initializer.value(), declaration.span());
    }
}
