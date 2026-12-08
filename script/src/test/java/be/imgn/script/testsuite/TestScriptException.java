package be.imgn.script.testsuite;

import java.io.Serial;

/// A test file that cannot be run as written: a malformed directive, no expectations, a bad file name. The test of
/// that file fails with this message.
final class TestScriptException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    TestScriptException(String message) {
        super(message);
    }
}
