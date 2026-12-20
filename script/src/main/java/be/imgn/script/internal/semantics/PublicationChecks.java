package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.vm.DefinitionRecord;
import be.imgn.script.internal.vm.Signature.CallableSignature;
import be.imgn.script.internal.vm.Signature.FunctionSignature;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Checks the paths a module publishes into the global scope with `export global` (E0306, milestone 6 design 7.2,
/// 7.3): a path that is defined, by the engine, the host or a module (another source of the batch included), or
/// that is a namespace, cannot be published, unless the host permits the module to replace the function defined
/// there; the module's function must then have the same signature, and, for a host function, take and return
/// only types the host passes: scalars, strings, declared classes, and structs whose primary record is the
/// record class the host function takes, since a replaced host function is called through its host bridge.
///
/// A publication is at the one-segment path of its declaration's name, so no prefix of it can be a definition.
final class PublicationChecks {

    private final BindingContext context;

    private PublicationChecks(BindingContext context) {
        this.context = context;
    }

    /// Checks the published declarations among `declarations`, the module's exported declarations in source
    /// order, and returns what the module publishes, without the uses, which binding the module's code records.
    static ModulePublications check(List<ExportChecks.ExportedDeclaration> declarations, BindingContext context) {
        var checks = new PublicationChecks(context);
        var published = new ArrayList<Symbol>();
        var replaced = new LinkedHashMap<String, CallableSignature>();
        for (var declaration : declarations) {
            if (!declaration.published()) {
                continue;
            }
            if (declaration.symbol() instanceof FunctionSymbol function && function.coroutine()) {
                // A snippet or a host binding never reaches a coroutine function (milestone 10 design 2.1).
                context.report(
                        DiagnosticCode.COROUTINE_MISUSED,
                        declaration.nameSpan(),
                        function.name(),
                        "it cannot be published into the global scope");
                continue;
            }
            published.add(declaration.symbol());
            var replacedSignature = checks.check(declaration);
            if (replacedSignature != null) {
                replaced.put(declaration.symbol().name(), replacedSignature);
            }
        }
        return new ModulePublications(published, replaced, List.of());
    }

    /// Checks one published declaration, reporting E0306 if its path is taken; returns the signature of the
    /// function it replaces with the host's permission, or `null` if it replaces none.
    private @Nullable CallableSignature check(ExportChecks.ExportedDeclaration declaration) {
        var path = declaration.symbol().name();
        var span = declaration.nameSpan();
        var existing = context.globalDefinitionAt(path);
        if (existing != null) {
            return checkReplacement(declaration, existing);
        }
        if (context.isNamespaceForPublication(path)) {
            context.report(DiagnosticCode.GLOBAL_PATH_TAKEN, span, "'" + path + "' is a namespace in the global scope");
            return null;
        }
        var otherPublisher = context.otherPublisherInBatch(path);
        if (otherPublisher != null) {
            reportTaken(path, "module '" + otherPublisher + "'", declaration);
        }
        return null;
    }

    /// Checks the publication of `declaration` at the path `existing` defines: a replacement the host permits
    /// this module, of a function with the same signature, returns the replaced signature; anything else is
    /// reported.
    private @Nullable CallableSignature checkReplacement(
            ExportChecks.ExportedDeclaration declaration, DefinitionRecord existing) {
        var path = existing.path();
        var permitted = !existing.engineLevel() && context.moduleName().equals(context.replacementPermission(path));
        if (!permitted || !(existing.signature() instanceof CallableSignature replaced)) {
            reportTaken(path, definerOf(existing), declaration);
            return null;
        }
        if (!(declaration.symbol() instanceof FunctionSymbol function) || !canReplace(function, replaced)) {
            var type = new FunctionType(replaced.parameterTypes(), replaced.returnType());
            context.report(
                    DiagnosticCode.GLOBAL_PATH_TAKEN,
                    declaration.nameSpan(),
                    "'" + path + "' can be replaced only by a function of type '" + type.displayName() + "'");
            return null;
        }
        return replaced;
    }

    /// Returns whether `function` can replace a function of signature `replaced`: the same parameter and return
    /// types, and for a host function, each struct among them with the host's record class as its primary
    /// record.
    private boolean canReplace(FunctionSymbol function, CallableSignature replaced) {
        if (!function.parameterTypes().equals(replaced.parameterTypes())
                || !function.returnType().equals(replaced.returnType())) {
            return false;
        }
        if (!(replaced instanceof FunctionSignature host)) {
            return true;
        }
        var methodType = host.methodType();
        for (var index = 0; index < host.parameterTypes().size(); index++) {
            if (!crossesAs(host.parameterTypes().get(index), methodType.parameterType(index))) {
                return false;
            }
        }
        return crossesAs(host.returnType(), methodType.returnType());
    }

    /// Returns whether a value of `type` crosses to and from the host as an object of `hostClass` through a host
    /// bridge (milestone 4 design 8.3): a struct as its primary record, any other type as itself.
    private boolean crossesAs(Type type, Class<?> hostClass) {
        if (!(type instanceof StructType(var struct))) {
            return true;
        }
        var primary = context.javaClasses().structRecords().primaryRecord(struct);
        return primary.isPresent() && primary.get().record().equals(hostClass);
    }

    private void reportTaken(String path, String definer, ExportChecks.ExportedDeclaration declaration) {
        context.report(
                DiagnosticCode.GLOBAL_PATH_TAKEN,
                declaration.nameSpan(),
                "'" + path + "' is already defined in the global scope by " + definer
                        + "; a module cannot replace another's definition unless the host permits it");
    }

    /// Returns how messages name the definer of `record`: `module 'waves'`, `the host` or `the engine`.
    private static String definerOf(DefinitionRecord record) {
        var module = record.module();
        if (module != null) {
            return "module '" + module + "'";
        }
        return record.engineLevel() ? "the engine" : "the host";
    }
}
