package be.imgn.script.internal.semantics;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.syntax.FunctionDeclaration;
import be.imgn.script.internal.syntax.ModuleSyntax;
import be.imgn.script.internal.syntax.Statement;
import be.imgn.script.internal.syntax.Statement.ConstantDeclaration;
import java.util.ArrayList;
import java.util.IdentityHashMap;

/// Resolves names and checks types, turning the syntax tree of a module into its bound tree. The work is split by
/// concern: [FunctionBinder] declares functions and binds their bodies, [StatementBinder] binds statements and blocks,
/// [ExpressionBinder] expressions, and [AssignmentBinder] assignments; [BindingContext] holds what they share.
///
/// Every function is declared first, then every top-level constant is declared and folded in source order (design
/// 3.2), then functions and top-level statements are bound in source order. Diagnostics come in that order: those of
/// function headers, then those of constants, then the others.
///
/// One mistake gives one diagnostic: an expression with an error has the error type, and no diagnostic is ever
/// reported about an expression of the error type.
public final class Checker {

    private Checker() {}

    /// Checks `module` and returns its bound tree; problems are reported to `diagnostics`.
    public static BoundModule check(ModuleSyntax module, String moduleName, DiagnosticBag diagnostics) {
        return check(module, moduleName, new BindingContext(diagnostics));
    }

    /// Checks `module` with `context`, which tests can inspect afterwards.
    static BoundModule check(ModuleSyntax module, String moduleName, BindingContext context) {
        var statements = new ExpressionBinder(context).statements();
        var functionBinder = new FunctionBinder(context, statements);
        var symbols = new IdentityHashMap<FunctionDeclaration, FunctionSymbol>();
        for (var item : module.items()) {
            if (item instanceof FunctionDeclaration declaration) {
                symbols.put(declaration, functionBinder.declare(declaration));
            }
        }
        bindTopLevelConstants(module, statements.constants());
        var functions = new ArrayList<BoundFunction>();
        var boundStatements = new ArrayList<BoundStatement>();
        var unreachableWarning = new UnreachableWarning(context);
        for (var item : module.items()) {
            switch (item) {
                case FunctionDeclaration declaration ->
                    functions.add(functionBinder.bind(declaration, requireNonNull(symbols.get(declaration))));
                case Statement statement -> {
                    unreachableWarning.check(!context.reachable(), statement.span());
                    var bound = statements.bind(statement);
                    boundStatements.add(bound);
                    context.setReachable(context.reachable() && bound.completesNormally());
                }
            }
        }
        return new BoundModule(moduleName, module.source(), functions, boundStatements);
    }

    /// Declares every top-level constant, then folds them in source order, so that a constant's initialiser sees the
    /// constants declared before it, and every function sees all of them.
    private static void bindTopLevelConstants(ModuleSyntax module, ConstantBinder constants) {
        var declarations = new ArrayList<ConstantDeclaration>();
        var symbols = new ArrayList<ConstantSymbol>();
        for (var item : module.items()) {
            if (item instanceof ConstantDeclaration declaration) {
                declarations.add(declaration);
                symbols.add(constants.declareTopLevel(declaration));
            }
        }
        for (var index = 0; index < declarations.size(); index++) {
            constants.bindInitializer(declarations.get(index), symbols.get(index));
        }
    }
}
