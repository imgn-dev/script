package be.imgn.script;

import be.imgn.script.internal.runtime.ScriptStacks;
import java.io.Serial;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// A runtime fault in script code, such as an integer division by zero. A trap ends the current call from the host
/// into the VM; scripts cannot catch it. The VM stays usable afterwards.
///
/// Every trap names its kind, the module at fault (the module of the innermost script frame), and the script stack
/// trace. Its Java stack trace also contains the script frames, with script source names and lines.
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
        this(kind, null);
    }

    /// Creates a trap caused by `cause`, a JVM error raised where the fault happened, such as a stack overflow: the
    /// trap takes the cause's stack trace, and its script frames come from it.
    ScriptTrap(TrapKind kind, @Nullable Throwable cause) {
        super(kind.description(), cause);
        this.kind = kind;
        // The Java stack trace was captured by the superclass constructor; the script frames are computed now, while
        // the trap is created, so that the fields can be final.
        if (cause != null) {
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
    ///     keep it
    /// @since 0.1.0
    public List<ScriptStackFrame> scriptStackTrace() {
        return scriptStackTrace == null ? List.of() : scriptStackTrace;
    }

    /// Returns the module at fault: the module of the innermost script frame.
    ///
    /// @return the name of the module whose code trapped, or the empty string if the trap has no script frame
    /// @since 0.1.0
    public String moduleName() {
        return moduleName;
    }
}
