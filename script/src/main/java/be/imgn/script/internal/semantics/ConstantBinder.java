package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.syntax.ModifiedUtf8;
import be.imgn.script.internal.syntax.Statement.ConstantDeclaration;
import java.util.List;

/// Binds `const` declarations (design 3.2): each initialiser is checked and folded once, and its value is stored with
/// the constant's symbol, so that every use reads it. Top-level constants are declared, then folded in source order,
/// before any function body or top-level statement is bound; a constant in a block is bound where it is declared.
final class ConstantBinder {

    private final BindingContext context;
    private final ExpressionBinder expressions;

    ConstantBinder(BindingContext context, ExpressionBinder expressions) {
        this.context = context;
        this.expressions = expressions;
    }

    /// Creates the symbol of a top-level constant and declares it in the module scope, unless its name cannot be
    /// declared there; the symbol is returned either way, so that its initialiser is still checked.
    ConstantSymbol declareTopLevel(ConstantDeclaration declaration) {
        var symbol = new ConstantSymbol(declaration.name(), declaration.span());
        if (context.checkDeclarable(declaration.name(), declaration.nameSpan())) {
            context.scope().declare(symbol);
        }
        return symbol;
    }

    /// Checks and folds the initialiser of `symbol`'s declaration, and stores the value with the symbol. A constant
    /// whose initialiser has an error, or cannot be folded, gets the error type.
    void bindInitializer(ConstantDeclaration declaration, ConstantSymbol symbol) {
        var initializer = expressions.bindValue(declaration.initializer());
        var typeSyntax = declaration.type();
        var type = initializer.type();
        if (typeSyntax != null) {
            type = context.resolveType(typeSyntax);
            initializer = context.requireType(initializer, type);
        }
        // Constants are folded before module variables are declared, so naming one reports nothing and gives the
        // error type: the constant reports it instead.
        if (context.takeUndeclaredModuleVariableUse()) {
            context.report(
                    DiagnosticCode.NOT_CONSTANT, declaration.initializer().span(), declaration.name());
            return;
        }
        if (type.isError() || initializer.type().isError()) {
            return;
        }
        switch (context.folder().fold(initializer)) {
            case ConstantFolder.Value value -> symbol.resolve(type, value.value());
            case ConstantFolder.Failure failure -> report(declaration, failure);
        }
    }

    /// Binds a constant declared in a block: its initialiser is bound before the constant is declared, as for a local
    /// (design 2). The declaration generates no code.
    BoundStatement bindInBlock(ConstantDeclaration declaration) {
        var symbol = new ConstantSymbol(declaration.name(), declaration.span());
        bindInitializer(declaration, symbol);
        if (context.checkDeclarable(declaration.name(), declaration.nameSpan())) {
            context.scope().declare(symbol);
        }
        return noCode(declaration);
    }

    /// Returns what a constant declaration compiles to: nothing, as an empty block.
    static BoundStatement noCode(ConstantDeclaration declaration) {
        return new BoundStatement.BlockStatement(new BoundBlock(List.of(), null, true, declaration.span()));
    }

    private void report(ConstantDeclaration declaration, ConstantFolder.Failure failure) {
        switch (failure.reason()) {
            case NOT_CONSTANT ->
                context.report(
                        DiagnosticCode.NOT_CONSTANT, declaration.initializer().span(), declaration.name());
            case DIVISION_BY_ZERO -> context.report(DiagnosticCode.CONSTANT_DIVISION_BY_ZERO, failure.span());
            case TOO_LONG ->
                context.report(
                        DiagnosticCode.STRING_TOO_LONG,
                        declaration.initializer().span(),
                        failure.length(),
                        ModifiedUtf8.MAXIMUM_CONSTANT_BYTES);
            // The budget is exhausted.
            default -> {
                if (context.folder().budget().firstExhaustionReport()) {
                    context.report(DiagnosticCode.CONSTANTS_TOO_LARGE, declaration.nameSpan(), FoldingBudget.LIMIT);
                }
            }
        }
    }
}
