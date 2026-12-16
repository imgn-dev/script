package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.syntax.ModuleSyntax;
import be.imgn.script.internal.syntax.SnippetSyntax;
import be.imgn.script.internal.vm.GlobalScope;

/// The top-level scope of an installed module, rebuilt by checking its source again, in which the console binds a
/// snippet (milestone 9 design 5.2): the snippet sees the module's private and exported names, its imports, then the
/// global scope, as a function body of the module does. The module's own diagnostics stay in the bag it was checked
/// with; the snippet's go to its own.
///
/// Call it as the compilation of the module ([CompilingModule]), so that types are named as the module names them.
public final class ModuleScope {

    private final BindingContext context;
    private final DiagnosticBag moduleDiagnostics;
    private final BoundModule module;

    private ModuleScope(BindingContext context, DiagnosticBag moduleDiagnostics, BoundModule module) {
        this.context = context;
        this.moduleDiagnostics = moduleDiagnostics;
        this.module = module;
    }

    /// Checks `syntax`, the module `moduleName`, against `globals`, reporting its problems to `diagnostics`, and
    /// returns its top-level scope, with E0289 reported only if `aliasWriteCheck`.
    public static ModuleScope check(
            ModuleSyntax syntax,
            String moduleName,
            GlobalScope globals,
            DiagnosticBag diagnostics,
            boolean aliasWriteCheck) {
        var context = new BindingContext(diagnostics, globals, moduleName, aliasWriteCheck);
        return new ModuleScope(context, diagnostics, Checker.check(syntax, moduleName, context));
    }

    /// Returns the module's bound tree, as checking it again gave it.
    public BoundModule module() {
        return module;
    }

    /// Binds `snippet` in this scope, as [Checker#checkSnippet] binds one in the global scope, and returns its bound
    /// tree; its problems are reported to `snippetDiagnostics`. A scope binds one snippet: the binders it shares
    /// with the module's checking report to the snippet's bag from now on.
    public BoundSnippet bindSnippet(SnippetSyntax snippet, ExpectedResult expected, DiagnosticBag snippetDiagnostics) {
        moduleDiagnostics.forwardTo(snippetDiagnostics);
        return new SnippetBinder(context).bind(snippet, expected);
    }
}
