package be.imgn.script.testsuite.fixtures;

import java.io.IOException;
import java.util.function.BiConsumer;

/// Throws from Java code called by scripts (milestone 3 design 6.1): checked and unchecked exceptions, from a
/// constructor and from methods, deep in Java code without a stack trace, and calls back into the VM, whose trap
/// must pass through.
public final class Failing {

    private final BiConsumer<String, String> callBack;

    /// Creates an object whose [#callBack(String, String)] fails, since it has no VM to call.
    public Failing() {
        this((module, function) -> {
            throw new IllegalStateException("no VM to call " + module + "." + function);
        });
    }

    /// Creates an object whose [#callBack(String, String)] calls `callBack`, which calls a function of a module of
    /// the VM. Its parameter is of a parameterized type, so scripts cannot call it; the test host does.
    public Failing(BiConsumer<String, String> callBack) {
        this.callBack = callBack;
    }

    /// A constructor that always throws an unchecked exception with `reason` as its message.
    public Failing(String reason) {
        throw new IllegalArgumentException(reason);
    }

    /// Throws an unchecked exception.
    public void failUnchecked() {
        throw new IllegalStateException("an unchecked failure");
    }

    /// Throws a checked exception.
    public int failChecked() throws IOException {
        throw new IOException("a checked failure");
    }

    /// Recurses `depth` times, then throws an exception without a stack trace.
    public void failDeep(int depth) {
        if (depth > 0) {
            failDeep(depth - 1);
        } else {
            throw new StacklessException();
        }
    }

    /// Calls the function `function` of the module `module` of the VM, through the callback of this object.
    public void callBack(String module, String function) {
        callBack.accept(module, function);
    }

    /// An exception without a stack trace, as some libraries throw for speed.
    public static final class StacklessException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        StacklessException() {
            super("a failure without a stack trace", null, false, false);
        }
    }
}
