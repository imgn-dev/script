package be.imgn.script.internal.runtime.support;

/// The handler of a comparison of collections whose equality helper overflowed the thread's stack (milestone 5
/// design 5.3): `$equals$n` recurses as deep as the data, and the JVM keeps only the innermost frames of a
/// [StackOverflowError]'s stack trace, which are then all frames of helpers, which have no line. The helpers
/// run no script code and change nothing, so the comparison is where the program stands: it raises a `call
/// depth exceeded` trap at its own line instead.
public final class Overflows {

    private Overflows() {}

    /// Returns the `call depth exceeded` trap that a comparison whose helper threw `overflow` raises, which its
    /// handler then throws. The trap is created here, while the comparison's script frames are on the stack, so
    /// its innermost script frame is the line of the comparison.
    public static Exception trap(StackOverflowError overflow) {
        return Traps.callDepthExceeded(overflow);
    }
}
