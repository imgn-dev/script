package be.imgn.script.internal.semantics;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.syntax.FunctionDeclaration;
import be.imgn.script.internal.syntax.ModuleSyntax;
import be.imgn.script.internal.syntax.SnippetSyntax;
import be.imgn.script.internal.syntax.Statement;
import be.imgn.script.internal.syntax.Statement.ConstantDeclaration;
import be.imgn.script.internal.syntax.TypeDeclaration;
import be.imgn.script.internal.vm.GlobalScope;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/// Resolves names and checks types, turning the syntax tree of a module into its bound tree. The work is split by
/// concern: [FunctionBinder] declares functions and binds their bodies, [StatementBinder] binds statements and blocks,
/// [ExpressionBinder] expressions, [AssignmentBinder] assignments, [ModuleVariableBinder] module variables and
/// [InitialisationOrder] checks that no call reads a module variable before its initialiser runs; [BindingContext]
/// holds what they share.
///
/// The module is checked in six passes (design 2.1): every type is declared, with its fields, methods and operators
/// ([TypeDeclarationBinder], milestone 4 design 1.1, 1.5); every function is declared; every top-level constant is
/// declared, and the constants and the fields' defaults are folded on demand ([ConstantResolution], design 3.2,
/// milestone 4 design 1.8); every module variable is declared; top-level statements and variable declarations are
/// bound in source order, which fixes each variable's type; then the bodies of functions and methods are bound, so
/// that they see every module variable with its type. Then the locals of a `Result` type that nothing reads are
/// reported ([UnreadResultWarning]), and the patterns of every `match` and `if let` are analysed (`PatternAnalysis`,
/// milestone 4 design 4.6), whatever errors the module has.
/// Diagnostics are reported in that order; the API sorts them by position.
///
/// One mistake gives one diagnostic: an expression with an error has the error type, and no diagnostic is ever
/// reported about an expression of the error type.
public final class Checker {

    private Checker() {}

    /// Checks `module` against the global definitions of `globals` and returns its bound tree; problems are reported to
    /// `diagnostics`.
    public static BoundModule check(
            ModuleSyntax module, String moduleName, GlobalScope globals, DiagnosticBag diagnostics) {
        return check(module, moduleName, globals, diagnostics, true);
    }

    /// Checks `module` as [#check(ModuleSyntax, String, GlobalScope, DiagnosticBag)] does, with E0289 reported only
    /// if `aliasWriteCheck` (milestone 5 plan refinement 6: off only so that a test can see the borrow checker
    /// catch what E0289 rejects).
    public static BoundModule check(
            ModuleSyntax module,
            String moduleName,
            GlobalScope globals,
            DiagnosticBag diagnostics,
            boolean aliasWriteCheck) {
        return check(module, moduleName, new BindingContext(diagnostics, globals, aliasWriteCheck));
    }

    /// Checks `module` with `context`, which tests can inspect afterwards.
    static BoundModule check(ModuleSyntax module, String moduleName, BindingContext context) {
        var types = new TypeDeclarationBinder(context, moduleName);
        types.declare(module);
        var expressions = new ExpressionBinder(context);
        var statements = expressions.statements();
        var functionBinder = new FunctionBinder(context, statements);
        var symbols = new IdentityHashMap<FunctionDeclaration, FunctionSymbol>();
        types.declareMethods(functionBinder, symbols);
        for (var item : module.items()) {
            if (item instanceof FunctionDeclaration declaration) {
                symbols.put(declaration, functionBinder.declare(declaration));
            }
        }
        context.startFoldingConstants(moduleVariableNames(module));
        resolveConstants(module, types, expressions);
        context.endFoldingConstants();
        var moduleVariables = statements.moduleVariables();
        for (var item : module.items()) {
            if (item instanceof Statement.VariableDeclaration declaration) {
                moduleVariables.declare(declaration);
            }
        }
        var boundStatements = bindTopLevelStatements(module, statements, context);
        var functions = new ArrayList<BoundFunction>();
        for (var declaration : functionDeclarations(module, types)) {
            functions.add(functionBinder.bind(declaration, requireNonNull(symbols.get(declaration))));
        }
        InitialisationOrder.check(functions, boundStatements, moduleVariables.variables(), context);
        var roots = patternRoots(functions, boundStatements);
        UnreadResultWarning.check(roots, context);
        var patterns = context.analysePatterns(roots);
        return new BoundModule(
                moduleName,
                module.source(),
                types.declaredTypes(),
                functions,
                boundStatements,
                context.dependencies(),
                patterns);
    }

    /// Returns the statements whose patterns are analysed: the top-level statements, and each function's body as a
    /// block statement.
    private static List<BoundStatement> patternRoots(List<BoundFunction> functions, List<BoundStatement> statements) {
        var roots = new ArrayList<BoundStatement>(statements);
        for (var function : functions) {
            roots.add(new BoundStatement.BlockStatement(function.body()));
        }
        return roots;
    }

    /// Returns the declarations of the functions, methods and operator definitions of `module`, in source order: a
    /// type's methods and operators where the type is declared, as `types` declared them.
    private static List<FunctionDeclaration> functionDeclarations(ModuleSyntax module, TypeDeclarationBinder types) {
        var declarations = new ArrayList<FunctionDeclaration>();
        for (var item : module.items()) {
            if (item instanceof FunctionDeclaration declaration) {
                declarations.add(declaration);
            } else if (item instanceof TypeDeclaration type) {
                declarations.addAll(types.functionsOf(type));
            }
        }
        return declarations;
    }

    /// Checks `snippet` against the global definitions of `globals` and the result the host expects (milestone 2
    /// design 6.1), and returns its bound tree; problems are reported to `diagnostics`.
    public static BoundSnippet checkSnippet(
            SnippetSyntax snippet, ExpectedResult expected, GlobalScope globals, DiagnosticBag diagnostics) {
        return checkSnippet(snippet, expected, globals, diagnostics, true);
    }

    /// Checks `snippet` as [#checkSnippet(SnippetSyntax, ExpectedResult, GlobalScope, DiagnosticBag)] does, with
    /// E0289 reported only if `aliasWriteCheck`.
    public static BoundSnippet checkSnippet(
            SnippetSyntax snippet,
            ExpectedResult expected,
            GlobalScope globals,
            DiagnosticBag diagnostics,
            boolean aliasWriteCheck) {
        return new SnippetBinder(new BindingContext(diagnostics, globals, aliasWriteCheck)).bind(snippet, expected);
    }

    /// Binds the top-level statements, variable declarations included, in source order.
    private static List<BoundStatement> bindTopLevelStatements(
            ModuleSyntax module, StatementBinder statements, BindingContext context) {
        var boundStatements = new ArrayList<BoundStatement>();
        var unreachableWarning = new UnreachableWarning(context);
        for (var item : module.items()) {
            if (item instanceof Statement statement) {
                unreachableWarning.check(!context.reachable(), statement.span());
                var bound = statements.bind(statement);
                boundStatements.add(bound);
                context.setReachable(context.reachable() && bound.completesNormally());
            }
        }
        return boundStatements;
    }

    /// Returns the names of the module variables. They are declared after the constants are folded and the field
    /// defaults bound, but their names are known then, so that a constant or default naming one is reported as not
    /// constant.
    private static Set<String> moduleVariableNames(ModuleSyntax module) {
        var variableNames = new HashSet<String>();
        for (var item : module.items()) {
            if (item instanceof Statement.VariableDeclaration declaration) {
                variableNames.add(declaration.name());
            }
        }
        return variableNames;
    }

    /// Declares every top-level constant, then folds the constants and the fields' defaults on demand (milestone 4
    /// design 1.8), so that a constant's initialiser sees the constants declared before it, a default every
    /// constant, and every function all of them.
    private static void resolveConstants(
            ModuleSyntax module, TypeDeclarationBinder types, ExpressionBinder expressions) {
        var constants = expressions.statements().constants();
        var resolution = expressions.constantResolution();
        for (var item : module.items()) {
            if (item instanceof ConstantDeclaration declaration) {
                resolution.addConstant(declaration, constants.declareTopLevel(declaration));
            }
        }
        resolution.addDefaults(types.defaults());
        resolution.resolveAll();
    }
}
