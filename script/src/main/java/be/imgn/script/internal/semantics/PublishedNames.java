package be.imgn.script.internal.semantics;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.vm.DefinitionFingerprint;
import be.imgn.script.internal.vm.Dependency;
import be.imgn.script.internal.vm.GlobalScope;
import be.imgn.script.internal.vm.ModuleExport;
import be.imgn.script.internal.vm.Signature;
import be.imgn.script.internal.vm.Signature.PublishedSignature;
import be.imgn.script.internal.vm.Signature.ScriptFunctionSignature;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/// The definitions modules published into the global scope (milestone 6 design 7.2), as the module or snippet
/// being compiled finds them: the outermost scope asks it for each name no inner scope declares, and it gives the
/// symbol through which the publication is used, as an import of it would be, except a function: its calls go
/// through the path's call site and its value is the path's, so that both follow a replacement (design 1.4,
/// 7.3). A host function a module replaced stays a host function's path, which is not a value (E0207): it gives
/// no symbol for it, and the global scope binds it as before.
///
/// It records each publication it gives a symbol for, in the order the names are first looked up, with its
/// fingerprint, which installing the module checks (design 6.5), and its signature, on which a snippet depends as
/// on a host definition. A check may look a name up before the module declares it, so the uses it returns are
/// those whose name still resolves to the publication's symbol once the module is bound.
final class PublishedNames implements Scope.SymbolSource {

    private final GlobalScope globals;

    /// Each publication looked up so far, by path, in the order of first lookup.
    private final Map<String, Use> uses = new LinkedHashMap<>();

    PublishedNames(GlobalScope globals) {
        this.globals = globals;
    }

    @Override
    public @Nullable Symbol symbolNamed(String name) {
        var known = uses.get(name);
        if (known != null) {
            return known.symbol();
        }
        var record = globals.lookup(name);
        var owner = record == null ? null : record.module();
        if (record == null || owner == null) {
            return null;
        }
        var symbol = switch (record.signature()) {
            case ScriptFunctionSignature function ->
                FunctionSymbol.published(name, function.parameterTypes(), function.returnType(), owner);
            case PublishedSignature(var export) -> ModuleImports.symbolOf(owner, export);
            default -> null;
        };
        if (symbol != null) {
            var ownerInterface = requireNonNull(globals.moduleInterface(owner), owner);
            var fingerprint = requireNonNull(ownerInterface.publication(name), name);
            uses.put(name, new Use(symbol, fingerprint, record.signature()));
        }
        return symbol;
    }

    /// Returns the type a module published at the path `name` (milestone 6 design 7.2), recording its use, or
    /// `null` if no type is published there.
    @Nullable
    Type type(String name) {
        var record = globals.lookup(name);
        if (record != null
                && record.signature() instanceof PublishedSignature(ModuleExport.TypeExport _)
                && symbolNamed(name) instanceof TypeSymbol type) {
            return type.type();
        }
        return null;
    }

    /// Returns a dependency on each publication used, with its signature and its fingerprint, in the order of
    /// first use: what a snippet, which records no fingerprints of its own, is checked against where it runs,
    /// among those `used` accepts.
    List<Dependency> dependencies(Predicate<Use> used) {
        var dependencies = new ArrayList<Dependency>();
        for (var entry : uses.entrySet()) {
            if (used.test(entry.getValue())) {
                var use = entry.getValue();
                dependencies.add(new Dependency(entry.getKey(), use.signature(), use.fingerprint()));
            }
        }
        return dependencies;
    }

    /// Returns the fingerprint of each publication used, by path, in the order of first use, among those `used`
    /// accepts.
    List<DefinitionFingerprint> uses(Predicate<Use> used) {
        var fingerprints = new ArrayList<DefinitionFingerprint>();
        for (var use : uses.values()) {
            if (used.test(use)) {
                fingerprints.add(use.fingerprint());
            }
        }
        return fingerprints;
    }

    /// Forgets every publication used so far: a snippet bound in the scope of a module this context checked uses
    /// only what it looks up itself (milestone 9 design 5.2).
    void forgetUses() {
        uses.clear();
    }

    /// A publication the code looked up.
    ///
    /// @param symbol the symbol it is used through
    /// @param fingerprint its interface fingerprint, by path
    /// @param signature its signature in the global scope
    record Use(Symbol symbol, DefinitionFingerprint fingerprint, Signature signature) {}
}
