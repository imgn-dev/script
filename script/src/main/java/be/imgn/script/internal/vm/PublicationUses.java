package be.imgn.script.internal.vm;

import be.imgn.script.internal.vm.Signature.ScriptFunctionSignature;
import org.jspecify.annotations.Nullable;

/// Compares a publication a unit was compiled against with the one at its path now (milestone 6 design 6.5,
/// 7.2): what installing a module checks for each publication of another module it uses, and installing or
/// reusing a snippet for each one it depends on.
final class PublicationUses {

    private PublicationUses() {}

    /// Returns the first difference between `use`, the fingerprint of a publication a unit was compiled
    /// against, and the publication at its path in `scope`, or `null` if it is still published with an equal
    /// fingerprint. A function's path may have changed owner by a replacement, which keeps its signature; any
    /// other definition must still be its module's, whose cell or type the unit links. `unit` is how messages
    /// name the unit: `module` or `snippet`.
    static DefinitionFingerprint.@Nullable Difference differenceFrom(
            DefinitionFingerprint use, GlobalScope scope, String unit) {
        var path = use.key();
        var record = scope.lookup(path);
        var owner = record == null ? null : record.module();
        var installedModule = owner == null ? null : scope.moduleInterface(owner);
        var installed = installedModule == null ? null : installedModule.publication(path);
        if (record == null || installed == null) {
            return new DefinitionFingerprint.Difference(
                    path, "'" + path + "' is no longer published in the global scope by a module");
        }
        if (!(record.signature() instanceof ScriptFunctionSignature)
                && !use.module().equals(owner)) {
            return new DefinitionFingerprint.Difference(
                    path,
                    "'" + path + "' is published by module '" + owner + "', not by module '" + use.module()
                            + "' as when the " + unit + " was compiled");
        }
        return use.differenceFrom(installed, unit);
    }
}
