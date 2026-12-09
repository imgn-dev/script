package be.imgn.script.internal.runtime.support;

import be.imgn.script.ScriptTrap;
import org.jspecify.annotations.Nullable;

/// What generated code calls at the boundary with the Java classes the engine declares (milestone 3 design 6.1,
/// 6.2, 7.4): the handler of every Java call turns the exception the call threw into a trap, or a mapped exception
/// into the `string` of its `Err`, and a result or field value declared non-null is checked right after the call or
/// read.
public final class JavaBoundary {

    private JavaBoundary() {}

    /// Returns the trap a Java call that threw `exception` raises, which the handler then throws: the exception
    /// itself if it is a [ScriptTrap] (a nested call into the VM that trapped passes through unchanged), else a new
    /// `java exception` trap caused by it. The trap is created here, while the script frames of the call are on the
    /// stack, so its innermost script frame is the line of the call, whatever the exception's own stack trace.
    public static Exception trap(Exception exception) {
        if (exception instanceof ScriptTrap) {
            return exception;
        }
        return Traps.javaException(exception);
    }

    /// Checks a value Java returned, or a field held, under a type declared non-null.
    ///
    /// @throws ScriptTrap of kind `java returned null` if it is `null`
    public static void checkReturned(@Nullable Object value) {
        if (value == null) {
            throw Traps.javaReturnedNull();
        }
    }

    /// Returns the error of a mapped exception whose `Err` holds a `string` (milestone 3 design 6.2): its message,
    /// or the simple name of its class when it has none.
    public static String messageOf(Exception exception) {
        var message = exception.getMessage();
        return message != null ? message : exception.getClass().getSimpleName();
    }
}
