package be.imgn.script.testsuite.fixtures;

/// An undeclared exception with a message: mapped alone, its `Err` is that message (milestone 3 design 6.2).
public final class BadInputException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /// Creates an exception with `message`.
    public BadInputException(String message) {
        super(message);
    }
}
