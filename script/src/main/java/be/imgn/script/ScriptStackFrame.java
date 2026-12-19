package be.imgn.script;

import static java.util.Objects.requireNonNull;

/// One frame of a script's call stack, as reported by a [ScriptTrap].
///
/// A frame of the module `monsters.skeleton`, loaded from `monsters/skeleton.script`, names both whole: its
/// `toString` is `hit (monsters/skeleton.script:4:12)`, as in a diagnostic, and its module the dotted name the host
/// passes to the VM.
///
/// Its location is the span of what the frame's code was running: for the innermost frame, the expression that
/// trapped, such as the call of a host function, the division or the indexing; for an outer frame, the call that
/// the next frame runs. A trap or a frame stopped in code that no such expression holds, such as a metered loop's
/// charge, has the span of the statement around it.
///
/// @param moduleName the module the code belongs to, its whole dotted name (`monsters.skeleton`)
/// @param functionName the script function, or `<module initialiser>` for top-level statements
/// @param location where in the source the frame's code stands, in the source the module was compiled from, named
///     as the host gave it, folders and all; for a frame whose source the trap could not find, the line alone,
///     with column 1 and empty offsets 0 ([ScriptTrap#scriptStackTrace()])
/// @since 0.1.0
public record ScriptStackFrame(String moduleName, String functionName, SourceLocation location) {

    /// Creates a stack frame.
    ///
    /// @throws NullPointerException if an argument is `null`
    /// @since 0.1.0
    public ScriptStackFrame {
        requireNonNull(moduleName, "moduleName");
        requireNonNull(functionName, "functionName");
        requireNonNull(location, "location");
    }

    /// Returns the name of the source the frame's code is in, as the host gave it, folders and all.
    ///
    /// @return the source name of [#location()]
    /// @since 0.1.0
    public String sourceName() {
        return location.sourceName();
    }

    /// Returns the 1-based source line where the frame's code stands.
    ///
    /// @return the line of [#location()]
    /// @since 0.1.0
    public int line() {
        return location.line();
    }

    /// Returns the 1-based column where the frame's code stands on its line, counted in UTF-16 code units.
    ///
    /// @return the column of [#location()]
    /// @since 0.1.0
    public int column() {
        return location.column();
    }

    /// Returns the frame as `functionName (sourceName:line:column)`, in the manner of a Java stack trace and of a
    /// diagnostic.
    ///
    /// @return a one-line description of this frame
    /// @since 0.1.0
    @Override
    public String toString() {
        return functionName + " (" + sourceName() + ":" + line() + ":" + column() + ")";
    }
}
