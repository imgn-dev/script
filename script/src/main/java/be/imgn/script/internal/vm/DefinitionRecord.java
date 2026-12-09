package be.imgn.script.internal.vm;

/// One global definition of a VM (design 7.1): its path, its signature and its identity. A record never changes; a
/// redefinition that changes the signature replaces the record with a new one.
///
/// The identity token is a plain object, new for each definition: two definitions of the same path with equal
/// signatures, one retired and one current, are told apart by it (design 6.4).
///
/// The records of an engine's definitions (design 1.3) are shared by every VM of the engine: they cannot be
/// redefined, so compilations do not record them as dependencies (design 4.2).
///
/// @param path the definition's path, such as `gold` or `character.current.MOD`
/// @param signature its kind, types and, for a constant, value
/// @param identity the token that identifies this definition
/// @param engineLevel whether the engine defines it, rather than a VM
public record DefinitionRecord(String path, Signature signature, Object identity, boolean engineLevel) {

    /// Creates the record of a new definition of a VM, with a new identity.
    static DefinitionRecord newDefinition(String path, Signature signature) {
        return new DefinitionRecord(path, signature, new Object(), false);
    }

    /// Creates the record of a new definition of an engine, with a new identity.
    static DefinitionRecord newEngineDefinition(String path, Signature signature) {
        return new DefinitionRecord(path, signature, new Object(), true);
    }
}
