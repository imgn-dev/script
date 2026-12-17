package be.imgn.script;

import static java.util.Objects.requireNonNull;

/// One frame of a script's call stack, as reported by a [ScriptTrap].
///
/// A frame of the module `monsters.skeleton`, loaded from `monsters/skeleton.script`, names both whole: its
/// `toString` is `hit (monsters/skeleton.script:4)`, as in a diagnostic, and its module the dotted name the host
/// passes to the VM.
///
/// @param moduleName the module the code belongs to, its whole dotted name (`monsters.skeleton`)
/// @param sourceName the name of the source the module was compiled from, as the host gave it, folders and all
/// @param functionName the script function, or `<module initialiser>` for top-level statements
/// @param line the 1-based source line
/// @since 0.1.0
public record ScriptStackFrame(String moduleName, String sourceName, String functionName, int line) {

    /// Creates a stack frame.
    ///
    /// @throws NullPointerException if a name is `null`
    /// @since 0.1.0
    public ScriptStackFrame {
        requireNonNull(moduleName, "moduleName");
        requireNonNull(sourceName, "sourceName");
        requireNonNull(functionName, "functionName");
    }

    /// Returns the frame as `functionName (sourceName:line)`, in the manner of a Java stack trace.
    ///
    /// @return a one-line description of this frame
    /// @since 0.1.0
    @Override
    public String toString() {
        return functionName + " (" + sourceName + ":" + line + ")";
    }
}
