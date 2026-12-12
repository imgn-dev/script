package be.imgn.script.internal.save;

import be.imgn.script.internal.runtime.FunctionIdentity;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.vm.ModuleStateSchema;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// Finds what a save's schema says of each function a value refers to, by its identity, in the function table
/// of its module's state schema (milestone 7 design 7.3): the installed module's, or for an unavailable value
/// of a failed installation, the failed installation's, or else the description a restore kept (B5). A
/// function taken through a global path has no table: its type is its holder's. Each table is indexed the first
/// time one of its functions is looked up.
final class FunctionDirectory {

    private final VmStateView view;

    /// The schema of each installed module, by name. Looked up only, never iterated.
    private final Map<String, ModuleStateSchema> installed = new HashMap<>();

    /// The functions of each schema looked up so far, by identity. Looked up only, never iterated.
    private final IdentityHashMap<ModuleStateSchema, Map<FunctionIdentity, SavedFunction>> tables =
            new IdentityHashMap<>();

    FunctionDirectory(VmStateView view) {
        this.view = view;
        for (var module : view.modules()) {
            installed.put(module.name(), module.schema());
        }
    }

    /// Returns the function `identity`, which a holder of type `holderType` (`null` for an enclosing function)
    /// refers to; `retired` says whether its slot was retired, so that its schema is a failed installation's.
    ///
    /// @throws IllegalStateException if no schema the VM knows defines it
    SavedFunction describe(FunctionIdentity identity, @Nullable FunctionType holderType, boolean retired) {
        if (identity.kind() == FunctionIdentity.Kind.GLOBAL_PATH && holderType != null) {
            return new SavedFunction(identity, holderType, List.of(), 0);
        }
        var schema = retired ? retiredOrInstalled(identity.module()) : installed.get(identity.module());
        var function = schema == null ? null : tableOf(schema).get(identity);
        if (function == null && retired) {
            function = view.restoredUnavailable(identity);
        }
        if (function == null) {
            throw new IllegalStateException("cannot save: no installed module defines the function '"
                    + identity.displayText() + "' of module '" + identity.module() + "'");
        }
        return function;
    }

    private @Nullable ModuleStateSchema retiredOrInstalled(String moduleName) {
        var retired = view.retiredSchema(moduleName);
        return retired != null ? retired : installed.get(moduleName);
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
}
