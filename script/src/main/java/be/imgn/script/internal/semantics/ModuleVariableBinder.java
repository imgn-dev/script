package be.imgn.script.internal.semantics;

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
            context.scope().declare(symbol);
        }
        symbols.put(declaration, symbol);
        variables.add(symbol);
    }

    /// Returns the declared module variables, in source order.
    List<ModuleVariableSymbol> variables() {
        return List.copyOf(variables);
    }

    /// Binds the declaration of a declared module variable: its initialiser, then its type.
    BoundStatement bind(VariableDeclaration declaration) {
        var symbol = symbols.get(declaration);
        if (symbol == null) {
            throw new IllegalStateException("module variable '" + declaration.name() + "' was not declared");
        }
        // Milestone 3 design 6.3 counts a module variable's initialiser among the positions that clear the flag.
        var initializer = context.withStackEmpty(
                false, () -> expressions.bindInitializer(declaration.initializer(), declaration.type()));
        symbol.resolve(initializer.type());
        return new BoundStatement.ModuleVariableDeclaration(symbol, initializer.value(), declaration.span());
    }
}
