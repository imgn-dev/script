package be.imgn.script.internal.save;

import be.imgn.script.internal.runtime.FunctionIdentity;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.vm.ModuleStateSchema;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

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

    /// Returns the function `identity` as `schema`, the state schema of an installation of its module, describes
    /// it, then each of its enclosing functions, innermost first: what a save writes for a value of its slot
    /// once the slot is retired (design B5); `null` if the schema lacks one of them.
    public static @Nullable List<SavedFunction> chainIn(ModuleStateSchema schema, FunctionIdentity identity) {
        var chain = new ArrayList<SavedFunction>();
        for (@Nullable FunctionIdentity part = identity; part != null; part = part.enclosing()) {
            var function = describedIn(schema, part);
            if (function == null) {
                return null;
            }
            chain.add(function);
        }
        return chain;
    }

    /// Returns the function `identity` as `schema` describes it, or `null` if it has no such function.
    static @Nullable SavedFunction describedIn(ModuleStateSchema schema, FunctionIdentity identity) {
        for (var function : schema.functions()) {
            if (function.identity().equals(identity)) {
                return new SavedFunction(identity, function.type(), List.of(), 0);
            }
        }
        for (var lambda : schema.lambdas()) {
            if (lambda.identity().equals(identity)) {
                return new SavedFunction(identity, lambda.type(), lambda.captures(), 0);
            }
        }
        for (var handler : schema.handlers()) {
            if (handler.identity().equals(identity)) {
                return new SavedFunction(identity, handler.type(), List.of(), handler.bodyFingerprint());
            }
        }
        return null;
    }
}
