package be.imgn.script.testsuite.fixtures;

/// An undeclared exception whose `getMessage()` itself throws: mapped to a `string` error, converting it must trap
/// like any other Java exception reaching script code (milestone 3 design 6.2, 7.4).
public final class GarbledException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /// Creates an exception whose message cannot be read.
    public GarbledException() {}

    /// Throws: the message cannot be read.
    ///
    /// @throws IllegalStateException always
    @Override
    public String getMessage() {
        throw new IllegalStateException("the message is garbled");
    }
}
