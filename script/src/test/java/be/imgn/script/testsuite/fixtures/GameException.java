package be.imgn.script.testsuite.fixtures;

/// A declared exception class (milestone 3 design 6.2): mapped, it and its undeclared subclasses [NotFoundException]
/// and [RuleException] give an `Err` of this type, whose members scripts call.
public class GameException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final int code;

    /// Creates an exception with `message` and the error code `code`.
    public GameException(String message, int code) {
        super(message);
        this.code = code;
    }

    /// Returns the error code.
    public int code() {
        return code;
    }

    /// Returns the message.
    public String reason() {
        return String.valueOf(getMessage());
    }
}
