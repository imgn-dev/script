package be.imgn.script;

import be.imgn.script.internal.runtime.ScriptStacks;
import java.io.Serial;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// A runtime fault in script code, such as an integer division by zero. A trap ends the current call from the host
/// into the VM; scripts cannot catch it. The VM stays usable afterwards.
///
/// Every trap names its kind, the module at fault (the module of the innermost script frame, or for a
/// [TrapKind#FUNCTION_UNAVAILABLE] trap the module of the function that is not available), and the script stack
/// trace. Its Java stack trace also contains the script frames, with script source names and lines. The frames
/// of a snippet name `<snippet>` as their module and function, and those of a module's top-level statements
/// name the function `<module initialiser>`.
///
/// @since 0.1.0
public final class ScriptTrap extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    private final TrapKind kind;

    /// The script frames, innermost first. Records are not serializable, so the field is transient, and `null` in a
    /// deserialized trap.
    private final transient @Nullable List<ScriptStackFrame> scriptStackTrace;

    private final String moduleName;

    ScriptTrap(TrapKind kind) {
        this(kind, (Throwable) null);
    }

    /// Creates a trap whose script frames come from the stack where it is created, but which names `moduleName` as
    /// the module at fault: a call through a function value of a failed installation, whose innermost frame is the
    /// caller's (milestone 6 design 2.5, 8).
    ScriptTrap(TrapKind kind, String moduleName) {
        super(kind.description());
        this.kind = kind;
        this.scriptStackTrace = ScriptStacks.scriptFrames(getStackTrace());
        this.moduleName = moduleName;
    }

    /// Creates a trap caused by `cause`, a JVM error raised where the fault happened, such as a stack overflow: the
    /// trap takes the cause's stack trace, and its script frames come from it.
    ScriptTrap(TrapKind kind, @Nullable Throwable cause) {
        this(kind, cause, cause == null);
    }

    /// Creates a trap caused by `cause`. With `ownStackTrace`, the trap keeps the stack trace captured where it is
    /// created, and its script frames come from it: for a fault raised while the script frames that caused it are
    /// still on the stack, such as an exception of a host function, whose own trace may be empty or belong to
    /// another thread (milestone 2 design 9). Otherwise it takes the cause's stack trace.
    ScriptTrap(TrapKind kind, @Nullable Throwable cause, boolean ownStackTrace) {
        super(kind.description(), cause);
        this.kind = kind;
        // The Java stack trace was captured by the superclass constructor; the script frames are computed now, while
        // the trap is created, so that the fields can be final.
        if (cause != null && !ownStackTrace) {
            // The fault happened where the cause was raised, deeper than where the trap is created.
            setStackTrace(cause.getStackTrace());
        }
        var frames = ScriptStacks.scriptFrames(getStackTrace());
        this.scriptStackTrace = frames;
        this.moduleName = frames.isEmpty() ? "" : frames.getFirst().moduleName();
    }

    /// Returns the kind of fault.
    ///
    /// @return the kind of this trap
    /// @since 0.1.0
    public TrapKind kind() {
        return kind;
    }

    /// Returns the script frames at the point of the fault, innermost first.
    ///
    /// @return the script stack trace; empty only for a trap that went through Java serialization, which does not
    ///     keep it, and for one that [GlobalVariable#set(Object)] or [Vm#defineVariable] raise for a record's
    ///     `null` component, where no script code runs
    /// @since 0.1.0
    public List<ScriptStackFrame> scriptStackTrace() {
        return scriptStackTrace == null ? List.of() : scriptStackTrace;
    }

    /// Returns the module at fault: the module of the innermost script frame, except for a
    /// [TrapKind#FUNCTION_UNAVAILABLE] trap, which names the module of the function that is not available, such
    /// as a module whose installation failed.
    ///
    /// @return the name of the module whose code trapped, or the empty string if the trap has no script frame
    /// @since 0.1.0
    public String moduleName() {
        return moduleName;
    }
}
