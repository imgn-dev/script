package be.imgn.script;

/// The kinds of runtime faults ("traps") a script can cause. Later versions add kinds; hosts should not assume the
/// list is complete.
///
/// @since 0.1.0
public enum TrapKind {
    /// An `i32` division or remainder by zero.
    ///
    /// @since 0.1.0
    INTEGER_DIVISION_BY_ZERO("integer division by zero");

    private final String description;

    TrapKind(String description) {
        this.description = description;
    }

    /// Returns the description of this kind of trap, which is also the message of a [ScriptTrap] of this kind.
    ///
    /// @return a short lower-case description, such as `integer division by zero`
    /// @since 0.1.0
    public String description() {
        return description;
    }
}
