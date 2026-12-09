package be.imgn.script.testsuite.fixtures;

/// An undeclared subclass of the declared [GameException], of code 404.
public final class NotFoundException extends GameException {

    private static final long serialVersionUID = 1L;

    /// Creates an exception with `message`.
    public NotFoundException(String message) {
        super(message, 404);
    }
}
