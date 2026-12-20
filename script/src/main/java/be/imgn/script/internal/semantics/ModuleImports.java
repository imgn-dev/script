package be.imgn.script.internal.semantics;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.syntax.ImportDeclaration;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.vm.DefinitionFingerprint;
import be.imgn.script.internal.vm.GlobalScope;
import be.imgn.script.internal.vm.ModuleExport;
import be.imgn.script.internal.vm.ModuleInterface;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// The names a module's imports bind (milestone 6 design 6.2, 6.3), in a scope of their own between the module's
/// own top-level names and the global scope: modules (`import m;`, `import m as n;`), and the exports `from m
/// import a, b;` names. An import names a module installed in the snapshot the module is compiled against
/// (E0301), never the module itself (E0304), binds no predeclared name (E0215), and no name that the module
/// declares or another import binds (E0303). A name a module does not export is reported the same way whether it
/// is private or missing (E0302), so that a module's private names cannot be probed.
///
/// An import that was reported binds its names to erroneous symbols, so that their uses report nothing more.
final class ModuleImports {

    private final DiagnosticBag diagnostics;
    private final GlobalScope globals;
    private final String moduleName;
    private final Scope scope;

    /// The types `from` imports bind, by name; the error type for an erroneous one. Only looked up.
    private final Map<String, Type> types = new HashMap<>();

    /// The interface of each module imported, by name, in the order of the imports.
    private final Map<String, ModuleInterface> interfaces = new LinkedHashMap<>();

    /// The fingerprint of each export of another module used so far, by module and key, in the order of first
    /// use (milestone 6 design 6.5).
    private final Map<String, DefinitionFingerprint> uses = new LinkedHashMap<>();

    /// The symbol of each export reached so far, by module and name, so that every use of one export, through
    /// any import, shares its symbol. Only looked up.
    private final Map<String, Symbol> exportSymbols = new HashMap<>();

    /// Where each import and each name it binds go for an editor (milestone 9 design 6.2), or `null`.
    private final @Nullable SymbolRecorder symbols;

    /// Creates the imports of the module `moduleName`, compiled against `globals`, whose scope is inside
    /// `enclosing`, recording each import to `symbols` if not `null`.
    ModuleImports(
            DiagnosticBag diagnostics,
            GlobalScope globals,
            String moduleName,
            Scope enclosing,
            @Nullable SymbolRecorder symbols) {
        this.diagnostics = diagnostics;
        this.globals = globals;
        this.moduleName = moduleName;
        this.scope = new Scope(enclosing);
        this.symbols = symbols;
    }

    /// Returns the scope of the imported names, which the module's own scope encloses.
    Scope scope() {
        return scope;
    }

    /// Returns the name of the module being compiled.
    String moduleName() {
        return moduleName;
    }

    /// Returns the interfaces of the modules imported, in the order of the imports: those the module is
    /// compiled against.
    List<ModuleInterface> interfaces() {
        return List.copyOf(interfaces.values());
    }

    /// Returns the fingerprint of each export of another module the module uses, in the order of first use:
    /// what installing it checks against the installed modules (milestone 6 design 6.5).
    List<DefinitionFingerprint> uses() {
        return List.copyOf(uses.values());
    }

    /// Binds the names of `imports`, in source order, where the module's own top-level names are `ownNames`.
    void bind(List<ImportDeclaration> imports, Set<String> ownNames) {
        // The module each bound name was imported from, for E0303.
        var boundBy = new HashMap<String, String>();
        for (var declaration : imports) {
            var imported = interfaceOf(declaration.moduleName(), declaration.moduleSpan());
            if (symbols != null) {
                var named = new ModuleSymbol(declaration.moduleName(), declaration.moduleName(), imported);
                symbols.symbol(declaration.moduleSpan(), named);
            }
            switch (declaration) {
                case ImportDeclaration.ModuleImport module -> {
                    var symbol = new ModuleSymbol(module.boundName(), module.moduleName(), imported);
                    declare(symbol, module.boundNameSpan(), module.moduleName(), ownNames, boundBy);
                }
                case ImportDeclaration.FromImport from -> {
                    for (var name : from.names()) {
                        var symbol =
                                imported == null ? erroneous(name.name()) : export(imported, name.name(), name.span());
                        declare(symbol, name.span(), from.moduleName(), ownNames, boundBy);
                    }
                }
            }
        }
    }

    /// Returns the interface of the installed module `name`, written at `span`, recording it; or `null` after
    /// reporting that it is this module (E0304) or not installed (E0301), unless the engine's import rules
    /// refused it (E0319).
    private @Nullable ModuleInterface interfaceOf(String name, SourceSpan span) {
        if (name.equals(moduleName)) {
            diagnostics.report(DiagnosticCode.IMPORT_CYCLE, span, "module '" + name + "' imports itself");
            return null;
        }
        var imported = globals.moduleInterface(name);
        if (imported == null) {
            // An import the engine's rules refused (E0319) needs no second diagnostic.
            if (!diagnostics.reportedAt(DiagnosticCode.IMPORT_REFUSED, span)) {
                diagnostics.report(DiagnosticCode.MODULE_NOT_INSTALLED, span, name);
            }
            return null;
        }
        interfaces.putIfAbsent(name, imported);
        return imported;
    }

    /// Binds `symbol`, written at `span` in an import from the module `from`, unless its name is predeclared
    /// (E0215), or the module or an earlier import defines it (E0303).
    private void declare(
            Symbol symbol, SourceSpan span, String from, Set<String> ownNames, Map<String, String> boundBy) {
        var name = symbol.name();
        if (PredeclaredNames.lookup(name) != null) {
            diagnostics.report(DiagnosticCode.BUILT_IN_NAME_REDEFINED, span, name);
            return;
        }
        var earlier = boundBy.get(name);
        if (ownNames.contains(name) || earlier != null) {
            var where = earlier == null ? "" : " by the import from module '" + earlier + "'";
            diagnostics.report(DiagnosticCode.IMPORT_CONFLICT, span, name, from, where);
            return;
        }
        boundBy.put(name, from);
        scope.declare(symbol);
        if (symbols != null) {
            symbols.declaration(span, symbol, true);
        }
        if (symbol instanceof TypeSymbol type) {
            types.put(name, type.type());
        } else if (symbol instanceof ConstantSymbol constant && constant.type().isError()) {
            // An erroneous import may have been meant as a type.
            types.put(name, BuiltinType.ERROR);
        }
    }

    /// Returns the export `name` of `module`, written at `span`; an erroneous symbol after reporting that the
    /// module exports nothing of that name (E0302), or silently for a module whose import was reported.
    Symbol export(ModuleSymbol module, String name, SourceSpan span) {
        var imported = module.moduleInterface();
        return imported == null ? erroneous(name) : export(imported, name, span);
    }

    private Symbol export(ModuleInterface imported, String name, SourceSpan span) {
        var key = imported.moduleName() + "." + name;
        var known = exportSymbols.get(key);
        if (known != null) {
            return known;
        }
        var export = imported.export(name);
        if (export == null) {
            diagnostics.reportOnce(DiagnosticCode.NOT_EXPORTED, span, imported.moduleName(), name);
            return erroneous(name);
        }
        var symbol = symbolOf(imported.moduleName(), export);
        exportSymbols.put(key, symbol);
        uses.put(key, requireNonNull(imported.fingerprint(name), key));
        return symbol;
    }

    /// Returns the symbol through which this module uses `export` of the module `exporter`: the exporter's own
    /// function or type, which is the same in every module; or a constant or a variable of this module's view.
    static Symbol symbolOf(String exporter, ModuleExport export) {
        return switch (export) {
            case ModuleExport.FunctionExport function -> function.function();
            case ModuleExport.TypeExport type -> type.type();
            case ModuleExport.ConstantExport constant -> ConstantSymbol.imported(exporter, constant);
            case ModuleExport.VariableExport variable ->
                ModuleVariableSymbol.imported(exporter, variable.name(), variable.mutable(), variable.type());
        };
    }

    /// Returns a symbol of the error type for `name`, whose uses report nothing.
    private static Symbol erroneous(String name) {
        return ConstantSymbol.erroneous(name);
    }

    /// Returns the type a `from` import binds to `name`, or `null` if none does.
    @Nullable
    Type importedType(String name) {
        return types.get(name);
    }

    /// Returns the type `module.name` names, written at `span`: an exported type of the module bound as
    /// `module`; the error type after reporting that the module exports no such name (E0302), or silently after
    /// an import that was reported; `null` if `module` names no imported module, or if the export is not a
    /// type.
    @Nullable
    Type qualifiedType(String module, String name, SourceSpan span) {
        if (!(scope.lookupHere(module) instanceof ModuleSymbol imported)) {
            return null;
        }
        var symbol = export(imported, name, span);
        if (symbol instanceof TypeSymbol type) {
            return type.type();
        }
        return symbol instanceof ConstantSymbol constant && constant.type().isError() ? BuiltinType.ERROR : null;
    }

    /// Returns whether `type` is declared by another module than this one.
    boolean isForeign(TypeSymbol type) {
        return type.origin() instanceof TypeOrigin.ModuleOrigin(var declaring) && !declaring.equals(moduleName);
    }
}
