package be.imgn.script.internal.save;

import be.imgn.script.internal.runtime.FunctionIdentity;
import be.imgn.script.internal.runtime.support.FunctionSlot;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.vm.ModuleStateSchema;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// Finds what a save's schema says of each function a value refers to (milestone 7 design 7.3): a live slot's
/// function and its enclosing functions in the function table of its module's installed state schema; a retired
/// slot's in the description the VM kept for that very slot when it retired it (design B5), so that values of
/// several retired installations, of several reloads and of a restore each keep their own description, even
/// where they share an identity. A function taken through a global path has no table: its type is its holder's.
/// Each table is indexed the first time one of its functions is looked up.
final class FunctionDirectory {

    private final VmStateView view;

    /// The schema of each installed module, by name. Looked up only, never iterated.
    private final Map<String, ModuleStateSchema> installed = new HashMap<>();

    /// The functions of each schema looked up so far, by identity. Looked up only, never iterated.
    private final IdentityHashMap<ModuleStateSchema, Map<FunctionIdentity, SavedFunction>> tables =
            new IdentityHashMap<>();

    /// The coroutine functions of each schema looked up so far, by identity. Looked up only, never iterated.
    private final IdentityHashMap<ModuleStateSchema, Map<FunctionIdentity, ModuleStateSchema.Coroutine>>
            coroutineTables = new IdentityHashMap<>();

    FunctionDirectory(VmStateView view) {
        this.view = view;
        for (var module : view.modules()) {
            installed.put(module.name(), module.schema());
        }
    }

    /// Returns the function of the values of `slot`, which a holder of type `holderType` refers to, then its
    /// enclosing functions, innermost first.
    ///
    /// @throws IllegalStateException if the VM knows no description of it
    List<SavedFunction> chainOf(FunctionSlot slot, FunctionType holderType) {
        if (slot.isRetired()) {
            var kept = view.retiredFunction(slot);
            if (kept == null) {
                throw new IllegalStateException(
                        "cannot save: no description of the retired function '" + slot.displayText() + "'");
            }
            return kept;
        }
        var identity = slot.identity();
        if (identity.kind() == FunctionIdentity.Kind.GLOBAL_PATH) {
            return List.of(new SavedFunction(identity, holderType, List.of(), 0));
        }
        var chain = new ArrayList<SavedFunction>();
        for (@Nullable FunctionIdentity part = identity; part != null; part = part.enclosing()) {
            chain.add(defined(part));
        }
        return Collections.unmodifiableList(chain);
    }

    private SavedFunction defined(FunctionIdentity identity) {
        var schema = installed.get(identity.module());
        var function = schema == null ? null : tableOf(schema).get(identity);
        if (function == null) {
            throw new IllegalStateException("cannot save: no installed module defines the function '"
                    + identity.displayText() + "' of module '" + identity.module() + "'");
        }
        return function;
    }

    private Map<FunctionIdentity, SavedFunction> tableOf(ModuleStateSchema schema) {
        var table = tables.get(schema);
        if (table == null) {
            table = new HashMap<>();
            for (var function : schema.functions()) {
                table.put(function.identity(), new SavedFunction(function.identity(), function.type(), List.of(), 0));
            }
            for (var lambda : schema.lambdas()) {
                table.put(lambda.identity(), new SavedFunction(lambda.identity(), lambda.type(), lambda.captures(), 0));
            }
            for (var handler : schema.handlers()) {
                var function =
                        new SavedFunction(handler.identity(), handler.type(), List.of(), handler.bodyFingerprint());
                table.put(handler.identity(), function);
            }
            tables.put(schema, table);
        }
        return table;
    }

    /// Returns the coroutine function `identity` of an installed module (milestone 10 design 6.1), as its state
    /// schema describes it.
    ///
    /// @throws IllegalStateException if no installed module defines it
    ModuleStateSchema.Coroutine coroutine(FunctionIdentity identity) {
        var schema = installed.get(identity.module());
        var table = schema == null ? null : coroutineTableOf(schema);
        var coroutine = table == null ? null : table.get(identity);
        if (coroutine == null) {
            throw new IllegalStateException("cannot save: no installed module defines the coroutine function '"
                    + identity.displayText() + "' of module '" + identity.module() + "'");
        }
        return coroutine;
    }

    private Map<FunctionIdentity, ModuleStateSchema.Coroutine> coroutineTableOf(ModuleStateSchema schema) {
        var table = coroutineTables.get(schema);
        if (table == null) {
            table = new HashMap<>();
            for (var coroutine : schema.coroutines()) {
                table.put(coroutine.identity(), coroutine);
            }
            coroutineTables.put(schema, table);
        }
        return table;
    }
}
