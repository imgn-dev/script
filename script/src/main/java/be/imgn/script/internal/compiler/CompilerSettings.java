package be.imgn.script.internal.compiler;

/// The internal settings of every compilation of an engine (milestone 5 plan refinement 6): none of them is public
/// API.
///
/// @param borrowChecks whether the generated code calls the test-only borrow checker (`BorrowChecks`, milestone 5
///     design 13); `ApiAccess.Factory.enableBorrowChecks` turns it on for the engines of the tests
/// @param aliasWriteCheck whether the compiler rejects an operand that writes an alias after a read it would change
///     (E0289); off only through `ApiAccess.Factory.disableAliasWriteCheck`, so that a test can see the borrow
///     checker catch what E0289 rejects
public record CompilerSettings(boolean borrowChecks, boolean aliasWriteCheck) {

    /// The settings of a host's engine: no borrow checks, every rule enforced.
    public static final CompilerSettings PRODUCTION = new CompilerSettings(false, true);

    /// Returns these settings with the borrow checker on.
    public CompilerSettings withBorrowChecks() {
        return new CompilerSettings(true, aliasWriteCheck);
    }

    /// Returns these settings without the check of E0289.
    public CompilerSettings withoutAliasWriteCheck() {
        return new CompilerSettings(borrowChecks, false);
    }
}
