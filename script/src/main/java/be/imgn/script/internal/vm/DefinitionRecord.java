package be.imgn.script.internal.vm;

import org.jspecify.annotations.Nullable;

/// One global definition of a VM (design 7.1): its path, its signature, its identity, and its owner: the engine,
/// the host, or a module (milestone 6 design 7.1). A record never changes; a redefinition that changes the
/// signature replaces the record with a new one, and a module that takes over a function (design 7.3) replaces
/// it with one of the same identity, owned by that module.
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
/// @param module the name of the module that owns it, which published it or replaced it (milestone 6 design 7.2,
///     7.3); `null` for a definition of the host or the engine
public record DefinitionRecord(
        String path,
        Signature signature,
        Object identity,
        boolean engineLevel,
        @Nullable String module) {

    /// Creates the record of a new definition of a VM, with a new identity.
    static DefinitionRecord newDefinition(String path, Signature signature) {
        return new DefinitionRecord(path, signature, new Object(), false, null);
    }

    /// Creates the record of a new definition of an engine, with a new identity.
    static DefinitionRecord newEngineDefinition(String path, Signature signature) {
        return new DefinitionRecord(path, signature, new Object(), true, null);
    }

    /// Creates the record of a new definition that the module `module` publishes, with a new identity.
    public static DefinitionRecord newPublication(String path, Signature signature, String module) {
        return new DefinitionRecord(path, signature, new Object(), false, module);
    }

    /// Returns this definition, owned by the module `newOwner`, which replaced its function (milestone 6 design
    /// 7.3): its signature and identity are the same, so code compiled against it keeps working.
    public DefinitionRecord ownedBy(String newOwner) {
        return new DefinitionRecord(path, signature, identity, engineLevel, newOwner);
    }
}
