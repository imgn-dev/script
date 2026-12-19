package be.imgn.script.internal.semantics;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.runtime.ScriptStacks;
import be.imgn.script.internal.syntax.EventHandler;
import be.imgn.script.internal.syntax.FunctionDeclaration;
import be.imgn.script.internal.syntax.ImportDeclaration;
import be.imgn.script.internal.syntax.ModuleSyntax;
import be.imgn.script.internal.syntax.SnippetSyntax;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.Statement;
import be.imgn.script.internal.syntax.Statement.ConstantDeclaration;
import be.imgn.script.internal.syntax.TypeDeclaration;
import be.imgn.script.internal.vm.GlobalScope;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// Resolves names and checks types, turning the syntax tree of a module into its bound tree. The work is split
/// by concern: [FunctionBinder] declares functions and binds their bodies, [StatementBinder] binds statements
/// and blocks, [ExpressionBinder] expressions, [AssignmentBinder] assignments, [ModuleVariableBinder] module
/// variables; [InitialisationOrder] checks that no call reads a module variable before its initialiser runs,
/// and [ExportChecks] that no export uses a type private to the module (milestone 6 design 6.1);
/// [BindingContext] holds what they share.
///
/// The module is checked in six passes (design 2.1): every type is declared, with its fields, methods and
/// operators ([TypeDeclarationBinder], milestone 4 design 1.1, 1.5); every function is declared; every
/// top-level constant is declared, and the constants and the fields' defaults are folded on demand
/// ([ConstantResolution], design 3.2, milestone 4 design 1.8); every module variable is declared; top-level
/// statements and variable declarations are bound in source order, which fixes each variable's type, and the
/// exported declarations are checked; then the bodies of functions and methods are bound, so that they see
/// every module variable with its type. Then the locals of a `Result` type that nothing reads are reported
/// ([UnreadResultWarning]), and the patterns of every `match` and `if let` are analysed (`PatternAnalysis`,
/// milestone 4 design 4.6), whatever errors the module has. Diagnostics are reported in that order; the API
/// sorts them by position.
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
        return check(module, moduleName, globals, diagnostics, aliasWriteCheck, null);
    }

    /// Checks `module` as [#check(ModuleSyntax, String, GlobalScope, DiagnosticBag, boolean)] does, reporting each
    /// name it resolves and each declaration to `symbols` if not `null` (milestone 9 design 6.2).
    public static BoundModule check(
            ModuleSyntax module,
            String moduleName,
            GlobalScope globals,
            DiagnosticBag diagnostics,
            boolean aliasWriteCheck,
            @Nullable SymbolRecorder symbols) {
        var context = new BindingContext(diagnostics, globals, moduleName, aliasWriteCheck, symbols);
        return check(module, moduleName, context);
    }

    /// Checks `module` with `context`, which tests can inspect afterwards, as the compilation of `moduleName`
    /// ([CompilingModule]), so that its diagnostics name the types of other modules with their module.
    static BoundModule check(ModuleSyntax module, String moduleName, BindingContext context) {
        return CompilingModule.compile(moduleName, () -> checkModule(module, moduleName, context));
    }

    /// Checks `module` with `context`: its imports first (milestone 6 design 6.2), whose names its own
    /// declarations may use.
    private static BoundModule checkModule(ModuleSyntax module, String moduleName, BindingContext context) {
        context.imports().bind(importsOf(module), topLevelNames(module));
        var unexported = unexportedDefinitions(module);
        context.watchUses(unexported.keySet());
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
        var constants = resolveConstants(module, types, expressions);
        context.endFoldingConstants();
        var moduleVariables = statements.moduleVariables();
        for (var item : module.items()) {
            if (item instanceof Statement.VariableDeclaration declaration) {
                moduleVariables.declare(declaration);
            }
        }
        var boundStatements = bindTopLevelStatements(module, statements, context);
        var exported = exportedDeclarations(module, types, symbols, constants, moduleVariables);
        var exports = ExportChecks.check(exported, moduleName, context);
        var publications = PublicationChecks.check(exported, context);
        var functions = new ArrayList<BoundFunction>();
        for (var declaration : functionDeclarations(module, types)) {
            functions.add(functionBinder.bind(declaration, requireNonNull(symbols.get(declaration))));
        }
        functions.addAll(bindHandlers(module, functionBinder));
        InitialisationOrder.check(functions, boundStatements, moduleVariables.variables(), context);
        var bodies = bodiesOf(functions, context.lambdas(), boundStatements);
        var lambdas = context.lambdas();
        numberLambdas(lambdas);
        LambdaForms.decide(bodies, context);
        CaptureChanges.check(bodies, context);
        var roots = patternRoots(functions, lambdas, boundStatements);
        UnreadResultWarning.check(roots, context);
        unexported.forEach(context::reportUnused);
        var patterns = context.analysePatterns(roots);
        return new BoundModule(
                moduleName,
                module.source(),
                types.declaredTypes(),
                functions,
                lambdas,
                boundStatements,
                exports,
                context.dependencies(),
                context.imports().interfaces(),
                context.imports().uses(),
                publications.withUses(context.publicationUses()),
                patterns);
    }

    /// Binds the declared handlers of `module` (milestone 6 design 9.2), in source order, each numbered among
    /// the module's handlers of its event, from 1.
    private static List<BoundFunction> bindHandlers(ModuleSyntax module, FunctionBinder functionBinder) {
        var handlers = new ArrayList<BoundFunction>();
        // The number of handlers of each event so far, by path; looked up only.
        var ordinals = new HashMap<String, Integer>();
        for (var item : module.items()) {
            if (item instanceof EventHandler handler) {
                var ordinal = ordinals.merge(handler.path(), 1, Integer::sum);
                handlers.add(functionBinder.bindHandler(handler, ordinal));
            }
        }
        return handlers;
    }

    /// Returns the imports of `module`, in source order.
    private static List<ImportDeclaration> importsOf(ModuleSyntax module) {
        var imports = new ArrayList<ImportDeclaration>();
        for (var item : module.items()) {
            if (item instanceof ImportDeclaration declaration) {
                imports.add(declaration);
            }
        }
        return imports;
    }

    /// Returns where the name of each top-level `let` and `const` of `module` that it does not export is written,
    /// by name, in source order: those W0009 reports unless the module uses them.
    private static Map<String, SourceSpan> unexportedDefinitions(ModuleSyntax module) {
        var definitions = new LinkedHashMap<String, SourceSpan>();
        for (var item : module.items()) {
            switch (item) {
                case ConstantDeclaration constant
                when !constant.exported() -> definitions.putIfAbsent(constant.name(), constant.nameSpan());
                case Statement.VariableDeclaration variable
                when !variable.exported() && !variable.mutable() ->
                    definitions.putIfAbsent(variable.name(), variable.nameSpan());
                default -> {
                    // Exported definitions, variables, and items that are no definition are never reported.
                }
            }
        }
        return definitions;
    }

    /// Returns the names `module` declares at its top level: its functions, types, constants and module
    /// variables, which no import may bind (E0303).
    private static Set<String> topLevelNames(ModuleSyntax module) {
        var names = new HashSet<String>();
        for (var item : module.items()) {
            switch (item) {
                case FunctionDeclaration function -> names.add(function.name());
                case TypeDeclaration type -> names.add(type.name());
                case ConstantDeclaration constant -> names.add(constant.name());
                case Statement.VariableDeclaration variable -> names.add(variable.name());
                default -> {
                    // Other statements and imports declare no name of the module.
                }
            }
        }
        return names;
    }

    /// Returns the code of each body of the module: the top-level statements, then each function's and lambda's
    /// body.
    private static List<List<BoundStatement>> bodiesOf(
            List<BoundFunction> functions, List<LambdaSymbol> lambdas, List<BoundStatement> statements) {
        var bodies = new ArrayList<List<BoundStatement>>();
        bodies.add(statements);
        for (var function : functions) {
            bodies.add(function.body().statements());
        }
        for (var lambda : lambdas) {
            bodies.add(lambda.body().statements());
        }
        return bodies;
    }

    /// Numbers `lambdas`, in source order, among those written directly in the body of the same enclosing
    /// function, from 1 (milestone 6 design 1.6).
    static void numberLambdas(List<LambdaSymbol> lambdas) {
        // Keyed by identity; the module initialiser is the null key.
        var counts = new IdentityHashMap<@Nullable ValueFunction, Integer>();
        for (var lambda : lambdas) {
            var previous = counts.get(lambda.enclosing());
            var ordinal = previous == null ? 1 : previous + 1;
            counts.put(lambda.enclosing(), ordinal);
            lambda.number(ordinal);
        }
    }

    /// Returns the statements whose patterns are analysed: the top-level statements, and each function's and
    /// lambda's body as a block statement.
    private static List<BoundStatement> patternRoots(
            List<BoundFunction> functions, List<LambdaSymbol> lambdas, List<BoundStatement> statements) {
        var roots = new ArrayList<BoundStatement>(statements);
        for (var function : functions) {
            roots.add(new BoundStatement.BlockStatement(function.body()));
        }
        for (var lambda : lambdas) {
            roots.add(new BoundStatement.BlockStatement(lambda.body()));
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
        var context = new BindingContext(diagnostics, globals, ScriptStacks.SNIPPET_NAME, aliasWriteCheck);
        return new SnippetBinder(context).bind(snippet, expected);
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
    private static Map<ConstantDeclaration, ConstantSymbol> resolveConstants(
            ModuleSyntax module, TypeDeclarationBinder types, ExpressionBinder expressions) {
        var constants = expressions.statements().constants();
        var resolution = expressions.constantResolution();
        var symbols = new IdentityHashMap<ConstantDeclaration, ConstantSymbol>();
        for (var item : module.items()) {
            if (item instanceof ConstantDeclaration declaration) {
                var symbol = constants.declareTopLevel(declaration);
                symbols.put(declaration, symbol);
                resolution.addConstant(declaration, symbol);
            }
        }
        resolution.addDefaults(types.defaults());
        resolution.resolveAll();
        return symbols;
    }

    /// Returns the exported declarations of `module`, in source order, with the symbols the binders gave them:
    /// `types`, `functions` and `moduleVariables` for its types, functions and module variables, `constants`
    /// for its top-level constants.
    private static List<ExportChecks.ExportedDeclaration> exportedDeclarations(
            ModuleSyntax module,
            TypeDeclarationBinder types,
            Map<FunctionDeclaration, FunctionSymbol> functions,
            Map<ConstantDeclaration, ConstantSymbol> constants,
            ModuleVariableBinder moduleVariables) {
        var declarations = new ArrayList<ExportChecks.ExportedDeclaration>();
        for (var item : module.items()) {
            var exported = switch (item) {
                case FunctionDeclaration function
                when function.exported() ->
                    new ExportChecks.ExportedDeclaration(
                            requireNonNull(functions.get(function)), function.nameSpan(), function.published());
                case TypeDeclaration type
                when type.exported() ->
                    new ExportChecks.ExportedDeclaration(types.symbolOf(type), type.nameSpan(), type.published());
                case ConstantDeclaration constant
                when constant.exported() ->
                    new ExportChecks.ExportedDeclaration(
                            requireNonNull(constants.get(constant)), constant.nameSpan(), constant.published());
                case Statement.VariableDeclaration variable
                when variable.exported() ->
                    new ExportChecks.ExportedDeclaration(
                            moduleVariables.symbolOf(variable), variable.nameSpan(), variable.published());
                default -> null;
            };
            if (exported != null) {
                declarations.add(exported);
            }
        }
        return declarations;
    }
}
