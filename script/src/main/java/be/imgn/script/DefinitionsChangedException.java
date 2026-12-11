package be.imgn.script;

import java.io.Serial;

/// Thrown when a compiled unit is installed into a VM whose definitions no longer match those it was compiled
/// against: a definition it depends on was removed or changed its signature since the snapshot was taken, a
/// module it imports is not installed, or a definition of another module it uses changed: its signature, its
/// value for a constant, or the layout of a struct or enum it reaches.
///
/// The host can compile the source again against a new snapshot ([Vm#definitions()]).
///
/// @since 0.1.0
public final class DefinitionsChangedException extends IllegalStateException {

    @Serial
    private static final long serialVersionUID = 1L;

    private final String definitionName;

    DefinitionsChangedException(String definitionName, String message) {
        super(message);
        this.definitionName = definitionName;
    }

    /// Returns the path of the first definition, in the order the unit depends on them, that changed; for a
    /// module, the module, or its changed definition or type with the module's name.
    ///
    /// @return the path of the changed definition, such as `gold` or `character.current.level`; for a module,
    ///     such as `combat`, `combat.apply`, `combat.Damage` or `combat.Damage.scaled`
    /// @since 0.1.0
    public String definitionName() {
        return definitionName;
    }
}
