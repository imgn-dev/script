package be.imgn.script.internal.save;

import be.imgn.script.internal.runtime.FunctionIdentity;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.vm.ModuleStateSchema;
import java.util.List;

/// A function of a save's schema (milestone 7 design 4.4): its identity, its function type, its logical
/// captures if it is a lambda, and its body fingerprint if it is a declared handler.
///
/// @param identity its identity (milestone 6 design 1.6)
/// @param type its function type
/// @param captures a lambda's logical captures in capture order; empty for any other kind
/// @param bodyFingerprint a declared handler's body fingerprint (design 7.3); 0 for any other kind
public record SavedFunction(
        FunctionIdentity identity, FunctionType type, List<ModuleStateSchema.Capture> captures, long bodyFingerprint) {

    public SavedFunction {
        captures = List.copyOf(captures);
    }
}
