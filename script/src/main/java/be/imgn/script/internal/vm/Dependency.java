package be.imgn.script.internal.vm;

import org.jspecify.annotations.Nullable;

/// A global definition a compiled unit uses, with the signature the compiler saw (design 4.2). Installing the unit
/// checks that each of its dependencies still has that signature.
///
/// A snippet's dependency on a definition a module published (milestone 6 design 6.8) also carries that
/// publication's fingerprint, which is compared instead of the signature: the signature names the types of the
/// VM the snippet was compiled in, which another VM's install of the same module does not share, while the
/// fingerprint holds the signature's text and the layouts it reaches, as a module's uses of other modules do.
///
/// @param path the definition's path
/// @param signature its signature when the unit was compiled
/// @param publication the fingerprint of the publication at `path` when the unit was compiled, for a snippet's
///     dependency on a module's publication; `null` for any other
public record Dependency(
        String path, Signature signature, @Nullable DefinitionFingerprint publication) {

    /// Creates a dependency on a definition that is not a module's publication.
    public Dependency(String path, Signature signature) {
        this(path, signature, null);
    }
}
