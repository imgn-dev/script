package be.imgn.script;

import java.io.Serial;

/// Thrown when a compiled unit is installed into a VM whose definitions no longer match those it was compiled
/// against: a definition it depends on was removed or changed its signature since the snapshot was taken.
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

    /// Returns the path of the first definition, in the order the unit depends on them, that changed.
    ///
    /// @return the path of the changed definition, such as `gold` or `character.current.level`
    /// @since 0.1.0
    public String definitionName() {
        return definitionName;
    }
}
