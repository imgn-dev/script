package be.imgn.script.internal.vm;

import be.imgn.script.DefinitionsChangedException;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.vm.Signature.CallableSignature;
import be.imgn.script.internal.vm.Signature.FunctionSignature;
import be.imgn.script.internal.vm.Signature.PublishedSignature;
import be.imgn.script.internal.vm.Signature.ScriptFunctionSignature;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MutableCallSite;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// The definitions modules publish into a VM's global scope (milestone 6 design 7.2, 7.3), with the paths
/// reserved by the installations that run: a module's paths are checked when its installation starts, reserved
/// while its initialiser runs, so that neither the host nor another module defines one meanwhile, and defined
/// when the initialiser returns, or freed if it fails. A path's owner, the engine, the host or a module, is in
/// its record; only the owner defines it, unless the host permits a module to replace a function. Used on the
/// VM's thread only, by [GlobalState].
final class GlobalPublications {

    private final DefinitionTable table;
    private final Map<String, GlobalEntry> entries;

    /// The module whose installation reserved each path, by path, in the order they were reserved.
    private final Map<String, String> reservations = new LinkedHashMap<>();

    GlobalPublications(DefinitionTable table, Map<String, GlobalEntry> entries) {
        this.table = table;
        this.entries = entries;
    }

    /// Returns why the host may not define `path` because of a module: a module owns it, or an installation
    /// reserved it or a prefix of it; `null` if no module stands in the way.
    @Nullable
    String hostConflict(String path) {
        var record = table.lookup(path);
        if (record != null && record.module() != null) {
            return "module '" + record.module() + "' owns it, and only its owner defines it";
        }
        var reservedBy = reservations.get(path);
        if (reservedBy != null) {
            return "module '" + reservedBy + "', being installed, publishes it";
        }
        for (var prefix : GlobalPaths.namespacesOf(path)) {
            var owner = ownerOf(prefix);
            if (owner != null) {
                return "'" + prefix + "' is a definition of module '" + owner + "', so it cannot be a namespace";
            }
        }
        return null;
    }

    /// Permits the module `moduleName` to replace the function at `path` (design 7.3).
    ///
    /// @throws IllegalArgumentException if `path` names no function this VM defines: it is not defined, is a
    ///     namespace, is a definition of the engine, or is not a function
    void permitReplacement(String path, String moduleName) {
        var record = table.lookup(path);
        if (record == null) {
            var reason = table.isNamespace(path) ? "it is a namespace" : "it is not defined";
            throw new IllegalArgumentException("cannot permit replacing '" + path + "': " + reason);
        }
        if (record.engineLevel()) {
            throw new IllegalArgumentException("cannot permit replacing '" + path
                    + "': the engine defines it, and every VM of the engine shares its definitions");
        }
        if (!(record.signature() instanceof CallableSignature)) {
            throw new IllegalArgumentException("cannot permit replacing '" + path + "': it is not a function ('"
                    + record.signature().describe() + "'), and only a function can be replaced");
        }
        table.permit(path, moduleName);
    }

    /// Checks that the module `moduleName` may publish `publications` now, before anything of it is linked
    /// (design 7.2, 7.3): each new path is still free, and each replacement still permitted, of a function with
    /// the signature it was compiled against.
    ///
    /// @throws DefinitionsChangedException naming the first path, in `publications`' order, that was defined or
    ///     reserved since, or whose permission or signature changed
    void validate(String moduleName, List<Publication> publications) {
        for (var publication : publications) {
            var problem = problemOf(moduleName, publication, table, false);
            if (problem != null) {
                throw changed(publication.path(), problem);
            }
        }
    }

    /// Returns why the module `moduleName` may not make `publication` now, the definitions being `scope`: the
    /// VM's, or what they will be while a list of modules is checked. Its new path is no longer free, or its
    /// replacement is no longer permitted, unless `attested`, which a restore says of a module its save lists:
    /// the saved VM permitted what it replaces (milestone 7 design 10.1). `null` if it may.
    @Nullable
    String problemOf(String moduleName, Publication publication, GlobalScope scope, boolean attested) {
        var path = publication.path();
        var replaced = publication.replaced();
        return replaced == null
                ? freePathProblem(path, scope)
                : replacementProblem(path, replaced, moduleName, scope, attested);
    }

    /// Reserves the paths of `publications` for the module `moduleName`, whose initialiser is about to run.
    void reserve(String moduleName, List<Publication> publications) {
        for (var publication : publications) {
            reservations.put(publication.path(), moduleName);
        }
    }

    /// Frees the paths the module `moduleName` reserved, whose installation failed (design 2.5 rule 4).
    void release(String moduleName) {
        reservations.values().removeIf(moduleName::equals);
    }

    /// Defines the publications of the module whose interface is `moduleInterface` and whose initialiser has
    /// returned, and frees their reservations: a new path gets a record owned by the module and, for a function,
    /// a call site targeting the module's script call site; a replaced function's call site is retargeted to
    /// the module's function and the module becomes its owner, its permission used. The targets and cells are
    /// all found before any definition changes, so that a failure leaves none of the module's paths defined.
    void publish(ModuleInterface moduleInterface, List<Publication> publications, PublicationLinks links) {
        var moduleName = moduleInterface.moduleName();
        var changes = new ArrayList<Runnable>();
        for (var publication : publications) {
            var path = publication.path();
            var replaced = publication.replaced();
            if (replaced == null) {
                var entry = newEntry(path, moduleInterface.publishedSignature(path), moduleName, publication, links);
                changes.add(() -> define(entry));
            } else {
                var target = links.functionTarget(publication, replaced instanceof FunctionSignature);
                changes.add(() -> replace(path, moduleName, links.moduleIndex(), target));
            }
        }
        for (var change : changes) {
            change.run();
        }
        release(moduleName);
    }

    /// Returns a new entry of `publication`, a new path of the module whose interface is `moduleInterface`, with
    /// the target or cell `links` gives, not defined yet: the entry a reload defines once that module's
    /// initialisers ran, and to which the units of its batch link before (milestone 7 design 11.2, 11.5).
    static GlobalEntry newEntry(ModuleInterface moduleInterface, Publication publication, PublicationLinks links) {
        var path = publication.path();
        var signature = moduleInterface.publishedSignature(path);
        return newEntry(path, signature, moduleInterface.moduleName(), publication, links);
    }

    private static GlobalEntry newEntry(
            String path, Signature signature, String moduleName, Publication publication, PublicationLinks links) {
        var record = DefinitionRecord.newPublication(path, signature, moduleName);
        var cell = signature instanceof PublishedSignature(ModuleExport.VariableExport variable)
                ? links.variableCell(variable)
                : null;
        var callSite = signature instanceof ScriptFunctionSignature
                ? new MutableCallSite(links.functionTarget(publication, false))
                : null;
        return new GlobalEntry(record, cell, callSite, links.moduleIndex());
    }

    /// Defines the path of `entry`, which must be free, at the end of the definition order.
    void define(GlobalEntry entry) {
        table.add(entry.record());
        entries.put(entry.record().path(), entry);
    }

    /// Makes the module `moduleName`, of index `moduleIndex`, the owner of the function at `path`, whose call site
    /// then calls `target`, the
    /// previous record kept in the new one (design 7.3), and withdraws the permission it used.
    void replace(String path, String moduleName, int moduleIndex, MethodHandle target) {
        var entry = entries.get(path);
        if (entry == null) {
            throw new IllegalStateException("'" + path + "' is not a function of this VM");
        }
        entry.callSite().setTarget(target);
        var owned = entry.record().ownedBy(moduleName);
        entry.replaceRecord(owned, moduleIndex);
        table.replace(owned);
        table.withdrawPermission(path);
    }

    /// Returns why a module cannot publish the new path `path`: it is defined, a namespace, under a definition,
    /// or reserved; `null` if it is free.
    private @Nullable String freePathProblem(String path, GlobalScope scope) {
        var record = scope.lookup(path);
        if (record != null) {
            return "'" + path + "' was defined in the global scope by " + definerOf(record)
                    + " since the module was compiled";
        }
        if (scope.isNamespace(path)) {
            return "'" + path + "' became a namespace of the global scope since the module was compiled";
        }
        var reservedBy = reservations.get(path);
        if (reservedBy != null) {
            return "'" + path + "' is published by module '" + reservedBy + "', which is being installed";
        }
        return null;
    }

    /// Returns why the module `moduleName` cannot replace the function at `path`, which had the signature
    /// `replaced` when it was compiled: the permission was withdrawn or given to another module, or the path
    /// is no longer a function of that signature; `null` if it can. A replacement `attested` needs no permission.
    private @Nullable String replacementProblem(
            String path, CallableSignature replaced, String moduleName, GlobalScope scope, boolean attested) {
        var permitted = scope.replacementPermission(path);
        if (!attested && !moduleName.equals(permitted)) {
            return permitted == null
                    ? "the host no longer permits module '" + moduleName + "' to replace '" + path + "'"
                    : "the host permitted module '" + permitted + "' to replace '" + path
                            + "' since the module was compiled";
        }
        var record = scope.lookup(path);
        if (record == null || !record.signature().equals(replaced)) {
            var now = record == null
                    ? "is not defined"
                    : "is '" + record.signature().describe() + "'";
            return "'" + path + "' was '" + replaced.describe() + "' when the module was compiled, and now " + now;
        }
        var reservedBy = reservations.get(path);
        if (reservedBy != null) {
            return "'" + path + "' is being replaced by module '" + reservedBy + "'";
        }
        return null;
    }

    /// Returns the module that owns `path`, or `null` if a module neither owns nor reserved it.
    private @Nullable String ownerOf(String path) {
        var record = table.lookup(path);
        return record != null && record.module() != null ? record.module() : reservations.get(path);
    }

    /// Returns how messages name the definer of `record`: `module 'waves'`, `the host` or `the engine`.
    static String definerOf(DefinitionRecord record) {
        if (record.module() != null) {
            return "module '" + record.module() + "'";
        }
        return record.engineLevel() ? "the engine" : "the host";
    }

    private static DefinitionsChangedException changed(String path, String message) {
        return ApiAccess.factory().newDefinitionsChangedException(path, message);
    }
}
