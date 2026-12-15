package be.imgn.script.internal.compiler;

/// The internal settings of every compilation of an engine (milestone 5 plan refinement 6): none of them is public
/// API.
///
/// @param borrowChecks whether the generated code calls the test-only borrow checker (`BorrowChecks`, milestone
/// 5
///     design 13); `ApiAccess.Factory.enableBorrowChecks` turns it on for the engines of the tests
/// @param aliasWriteCheck whether the compiler rejects an operand that writes an alias after a read it would
/// change
///     (E0289); off only through `ApiAccess.Factory.disableAliasWriteCheck`, so that a test can see the borrow
///     checker catch what E0289 rejects
/// @param metered whether the generated code charges the VM's meter (milestone 8 design MS1): the engine's
///     `metering(true)`
public record CompilerSettings(boolean borrowChecks, boolean aliasWriteCheck, boolean metered) {

    /// The settings of a host's engine: no borrow checks, every rule enforced, unmetered.
    public static final CompilerSettings PRODUCTION = new CompilerSettings(false, true, false);

    /// Returns these settings with the borrow checker on.
    public CompilerSettings withBorrowChecks() {
        return new CompilerSettings(true, aliasWriteCheck, metered);
    }

    /// Returns these settings without the check of E0289.
    public CompilerSettings withoutAliasWriteCheck() {
        return new CompilerSettings(borrowChecks, false, metered);
    }

    /// Returns these settings, metered or not as `metering` says.
    public CompilerSettings withMetering(boolean metering) {
        return new CompilerSettings(borrowChecks, aliasWriteCheck, metering);
    }
}
