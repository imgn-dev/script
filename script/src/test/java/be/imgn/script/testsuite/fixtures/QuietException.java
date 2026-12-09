package be.imgn.script.testsuite.fixtures;

/// An undeclared exception without a message: mapped alone, its `Err` is its class's simple name,
/// `QuietException` (milestone 3 design 6.2).
public final class QuietException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /// Creates an exception without a message.
    public QuietException() {}
}
