package be.imgn.script.internal.semantics;

import be.imgn.script.TrapKind;
import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.syntax.ModifiedUtf8;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.Statement.ConstantDeclaration;
import java.util.List;

/// Binds `const` declarations (design 3.2): each initialiser is checked and folded once, and its value is stored
/// with the constant's symbol, so that every use reads it. Top-level constants are declared, then folded on demand
/// by [ConstantResolution] (milestone 4 design 1.8), before any function body or top-level statement is bound; a
/// constant in a block is bound where it is declared.
final class ConstantBinder {

    /// How E0226 names the initialiser of a constant: `the initialiser of constant 'c' is not a constant expression`.
    static final String CONSTANT_INITIALIZER = "initialiser of constant";

    /// What E0226 adds for a collection literal with elements (milestone 5 design 1.2).
    private static final String COLLECTION_LITERAL_SUFFIX = ": collection literals with elements are not constant";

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
            context.declare(symbol, declaration.nameSpan());
        }
        return symbol;
    }

    /// Checks and folds the initialiser of `symbol`'s declaration, and stores the value with the symbol. A constant
    /// whose initialiser has an error, or cannot be folded, gets the error type.
    void bindInitializer(ConstantDeclaration declaration, ConstantSymbol symbol) {
        var typeSyntax = declaration.type();
        var writtenType = typeSyntax == null ? null : context.resolveType(typeSyntax);
        var initializer = writtenType == null
                ? expressions.bindValue(declaration.initializer())
                : expressions.bindAs(declaration.initializer(), writtenType);
        var type = writtenType == null ? initializer.type() : writtenType;
        // Constants are folded before module variables are declared, so naming one reports nothing and gives the
        // error type: the constant reports it instead.
        if (context.takeUndeclaredModuleVariableUse()) {
            context.report(
                    DiagnosticCode.NOT_CONSTANT,
                    declaration.initializer().span(),
                    CONSTANT_INITIALIZER,
                    declaration.name(),
                    "");
            return;
        }
        if (type.isError() || initializer.type().isError()) {
            return;
        }
        switch (context.folder().fold(initializer)) {
            case ConstantFolder.Value value -> symbol.resolve(type, value.value());
            case ConstantFolder.Failure failure ->
                reportFailure(
                        failure,
                        declaration.initializer().span(),
                        declaration.nameSpan(),
                        CONSTANT_INITIALIZER,
                        declaration.name());
        }
    }

    /// Binds a constant declared in a block: its initialiser is bound before the constant is declared, as for a local
    /// (design 2). The declaration generates no code.
    BoundStatement bindInBlock(ConstantDeclaration declaration) {
        var symbol = new ConstantSymbol(declaration.name(), declaration.span());
        bindInitializer(declaration, symbol);
        if (context.checkDeclarable(declaration.name(), declaration.nameSpan())) {
            context.declare(symbol, declaration.nameSpan());
        }
        return noCode(declaration);
    }

    /// Returns what a constant declaration compiles to: nothing, as an empty block.
    static BoundStatement noCode(ConstantDeclaration declaration) {
        return new BoundStatement.BlockStatement(new BoundBlock(List.of(), null, true, declaration.span()));
    }

    /// Reports why the value at `valueSpan`, of what E0226 calls `description` and `name`, could not be folded.
    void reportFailure(
            ConstantFolder.Failure failure,
            SourceSpan valueSpan,
            SourceSpan nameSpan,
            String description,
            String name) {
        switch (failure.reason()) {
            case NOT_CONSTANT -> context.report(DiagnosticCode.NOT_CONSTANT, valueSpan, description, name, "");
            case COLLECTION_LITERAL ->
                context.report(DiagnosticCode.NOT_CONSTANT, valueSpan, description, name, COLLECTION_LITERAL_SUFFIX);
            case DIVISION_BY_ZERO -> context.report(DiagnosticCode.CONSTANT_DIVISION_BY_ZERO, failure.span());
            case INTEGER_OVERFLOW ->
                context.report(DiagnosticCode.CONSTANT_TRAPS, failure.span(), TrapKind.INTEGER_OVERFLOW.description());
            case CONVERSION_OUT_OF_RANGE ->
                context.report(
                        DiagnosticCode.CONSTANT_TRAPS, failure.span(), TrapKind.CONVERSION_OUT_OF_RANGE.description());
            case TOO_LONG ->
                context.report(
                        DiagnosticCode.STRING_TOO_LONG,
                        valueSpan,
                        failure.length(),
                        ModifiedUtf8.MAXIMUM_CONSTANT_BYTES);
            // The budget is exhausted.
            default -> {
                if (context.folder().budget().firstExhaustionReport()) {
                    context.report(DiagnosticCode.CONSTANTS_TOO_LARGE, nameSpan, FoldingBudget.LIMIT);
                }
            }
        }
    }
}
