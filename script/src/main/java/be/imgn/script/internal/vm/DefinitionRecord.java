package be.imgn.script.internal.vm;

import org.jspecify.annotations.Nullable;

/// One global definition of a VM (design 7.1): its path, its signature, its identity, and its owner: the engine,
/// the host, or a module (milestone 6 design 7.1). A record never changes; a redefinition that changes the
/// signature replaces the record with a new one, and a module that takes over a function (design 7.3) replaces
/// it with one of the same identity, owned by that module, which keeps the record it took over as `previous`.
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
/// @param previous the record this one took over, owned by the definer before the module `module` replaced its
///     function (milestone 6 design 7.3): what a reload of that module puts back while it compiles and checks its
///     new version (milestone 7 design 11.2); `null` for a definition no module replaced
public record DefinitionRecord(
        String path,
        Signature signature,
        Object identity,
        boolean engineLevel,
        @Nullable String module,
        @Nullable DefinitionRecord previous) {

    /// Creates the record of a new definition of a VM, with a new identity.
    static DefinitionRecord newDefinition(String path, Signature signature) {
        return new DefinitionRecord(path, signature, new Object(), false, null, null);
    }

    /// Creates the record of a new definition of an engine, with a new identity.
    static DefinitionRecord newEngineDefinition(String path, Signature signature) {
        return new DefinitionRecord(path, signature, new Object(), true, null, null);
    }

    /// Creates the record of a new definition that the module `module` publishes, with a new identity.
    public static DefinitionRecord newPublication(String path, Signature signature, String module) {
        return new DefinitionRecord(path, signature, new Object(), false, module, null);
    }

    /// Returns this definition, owned by the module `newOwner`, which replaced its function (milestone 6 design
    /// 7.3): its signature and identity are the same, so code compiled against it keeps working, and this record
    /// is its previous one.
    public DefinitionRecord ownedBy(String newOwner) {
        return new DefinitionRecord(path, signature, identity, engineLevel, newOwner, this);
    }

    /// Returns this definition with the signature `newSignature`, of the same fingerprint, which a reload's new
    /// version of the publishing module states with its own types (milestone 7 design 11.2): the same identity,
    /// owner and chain of previous records, each with the new signature too, so that snippets linked against it
    /// stay valid and later compilations use the new types.
    DefinitionRecord withSignature(Signature newSignature) {
        var newPrevious = previous == null ? null : previous.withSignature(newSignature);
        return new DefinitionRecord(path, newSignature, identity, engineLevel, module, newPrevious);
    }

    /// Returns the first record of this definition's chain: the one its publisher, a module or the host, defined,
    /// before any module replaced its function.
    public DefinitionRecord first() {
        var record = this;
        for (var earlier = previous; earlier != null; earlier = earlier.previous()) {
            record = earlier;
        }
        return record;
    }
}
