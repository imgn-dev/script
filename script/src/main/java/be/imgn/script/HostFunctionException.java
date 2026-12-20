package be.imgn.script;

import static java.util.Objects.requireNonNull;

import java.io.Serial;

/// The exception a host function throws to fail on purpose, with a message for the script's author: the call traps
/// at the script's calling line, as any exception of a host function does ([TrapKind#JAVA_EXCEPTION]), but the
/// trap's message is this exception's message alone, without the exception's class, so that
/// [ScriptTrap#render()] reads as a diagnostic of the script.
///
/// ```java
/// vm.defineFunction("spawn", Spawn.class, name -> {
///     if (!monsters.containsKey(name)) {
///         throw new HostFunctionException("no monster named '" + name + "'");
///     }
///     return monsters.get(name).spawn();
/// });
/// // monsters/skeleton.script:12: no monster named 'skeletn'
/// //     at summon (monsters/skeleton.script:12)
/// ```
///
/// Any other exception of a host function traps too, with the message `java exception: ` followed by the
/// exception's class and message, unless the engine names its type for the message alone
/// ([Engine.Builder#plainTrapMessages(Class...)]): a host whose code must not depend on this library reports a
/// problem of the script with its own exceptions, or the JDK's, that way.
///
/// @since 0.1.0
public class HostFunctionException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    /// Creates the exception.
    ///
    /// @param message what went wrong, for the script's author
    /// @throws NullPointerException if `message` is `null`
    /// @since 0.1.0
    public HostFunctionException(String message) {
        super(requireNonNull(message, "message"));
    }

    /// Creates the exception, caused by `cause`, which the trap keeps as its cause's cause.
    ///
    /// @param message what went wrong, for the script's author
    /// @param cause the failure that made the host function fail
    /// @throws NullPointerException if an argument is `null`
    /// @since 0.1.0
    public HostFunctionException(String message, Throwable cause) {
        super(requireNonNull(message, "message"), requireNonNull(cause, "cause"));
    }

    /// Returns the message, which is never `null`.
    ///
    /// @return the message
    /// @since 0.1.0
    @Override
    public String getMessage() {
        return requireNonNull(super.getMessage());
    }
}
