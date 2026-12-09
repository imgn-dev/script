package be.imgn.script.testsuite.fixtures;

/// An undeclared subclass of the declared [GameException], of code 400.
public final class RuleException extends GameException {

    private static final long serialVersionUID = 1L;

    /// Creates an exception with `message`.
    public RuleException(String message) {
        super(message, 400);
    }
}
