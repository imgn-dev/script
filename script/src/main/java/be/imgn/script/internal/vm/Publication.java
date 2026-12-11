package be.imgn.script.internal.vm;

import be.imgn.script.internal.vm.Signature.CallableSignature;
import java.lang.constant.MethodTypeDesc;
import org.jspecify.annotations.Nullable;

/// A definition a module publishes into the global scope with `export global` (milestone 6 design 7.2), as its
/// compilation recorded it for installation: the path, which is the export's name, and for a function the type
/// of its method and, if it replaces the function another definer owns (design 7.3), that function's signature
/// when the module was compiled.
///
/// @param path the path, a single segment: the exported declaration's name
/// @param descriptor the type of the function's method, whose script call site the path's call site targets;
///     `null` for a type, a constant or a variable
/// @param replaced the signature of the function the module replaces with the host's permission, a host
///     function's or another module's published one; `null` for a path that was free
public record Publication(
        String path,
        @Nullable MethodTypeDesc descriptor,
        @Nullable CallableSignature replaced) {

    public Publication {
        if (replaced != null && descriptor == null) {
            throw new IllegalArgumentException("only a function replaces a function: " + path);
        }
    }
}
