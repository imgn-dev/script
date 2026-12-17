package be.imgn.script.internal.save;

import java.util.List;
import org.jspecify.annotations.Nullable;

/// A function identity of a save's schema (milestone 7 design 4.4, 7.2): what a function value of the file refers
/// to, and what the binding of a restore matches with the current code.
///
/// @param kind [SaveFormat#FUNCTION_NAMED], [SaveFormat#FUNCTION_HANDLER], [SaveFormat#FUNCTION_LAMBDA],
///     [SaveFormat#FUNCTION_GLOBAL_PATH] or [SaveFormat#FUNCTION_COROUTINE]
/// @param module the module that defines it; `global` for a global path
/// @param name its name, as a stack frame names it
/// @param enclosing the index of the function whose body contains a lambda directly, always below this one's;
///     [#NO_ENCLOSING] for any other kind
/// @param ordinal a lambda's or handler's ordinal; 0 for any other kind
/// @param fingerprint a lambda's fingerprint, or a coroutine function's body fingerprint; 0 for any other kind
/// @param type the index of its function type
/// @param captures a lambda's logical captures, in capture order; none for any other kind
/// @param bodyFingerprint a declared handler's body fingerprint; 0 for any other kind
/// @param coroutine a coroutine function's frame as the file describes it (milestone 10 design 6.1); `null` for any
///     other kind
public record SavedFunctionEntry(
        int kind,
        String module,
        String name,
        int enclosing,
        int ordinal,
        long fingerprint,
        int type,
        List<Capture> captures,
        long bodyFingerprint,
        @Nullable SavedCoroutine coroutine) {

    /// The enclosing index of a function that no function encloses.
    public static final int NO_ENCLOSING = -1;

    public SavedFunctionEntry {
        captures = List.copyOf(captures);
    }

    /// Returns whether a reference may name the installation constant of the function (milestone 7 design 4.2,
    /// V11): every function without captures has one, a lambda with captures none, and a coroutine function, which
    /// is never a value, none.
    public boolean hasConstant() {
        return captures.isEmpty() && coroutine == null;
    }

    /// A logical capture of a lambda.
    ///
    /// @param name the captured variable's name
    /// @param type the index of its type
    public record Capture(String name, int type) {}
}
