package be.imgn.script;

/// The kinds of runtime faults ("traps") a script can cause. Later versions add kinds; hosts should not assume the
/// list is complete.
///
/// @since 0.1.0
public enum TrapKind {
    /// An `i32` division or remainder by zero.
    ///
    /// @since 0.1.0
    INTEGER_DIVISION_BY_ZERO("integer division by zero"),

    /// A position outside a string: `s.substring(start, end)` unless `0 <= start <= end <= s.length`.
    ///
    /// @since 0.1.0
    INDEX_OUT_OF_BOUNDS("index out of bounds"),

    /// Script code recursed too deeply: the thread's stack overflowed. The trap's cause is the JVM's
    /// [StackOverflowError], and its script stack trace comes from that error, whose stack trace the JVM may
    /// have cut short (to 1024 frames by default), so the outermost frames of a deep recursion can be missing.
    ///
    /// The depth at which this happens depends on the thread's stack size and on how the JVM compiled the code, so
    /// it is not the same on every machine.
    ///
    /// @since 0.1.0
    CALL_DEPTH_EXCEEDED("call depth exceeded"),

    /// A host function threw an exception. The trap's cause is the exception; its script stack trace is that of
    /// the script call of the host function, whatever the exception's own stack trace (which can be empty).
    ///
    /// A [ScriptTrap] thrown by a host function, such as one raised by script code the host function called, is not
    /// wrapped: it passes through unchanged.
    ///
    /// @since 0.1.0
    JAVA_EXCEPTION("java exception"),

    /// A host function declared to return a `String` returned `null`, which no script value can be. The trap is
    /// raised right after the call, at the script call of the host function.
    ///
    /// @since 0.1.0
    JAVA_RETURNED_NULL("java returned null"),

    /// A function of `random` was called with an argument outside its domain: `random.nextI32(bound)` with
    /// `bound <= 0`, the `i32` form of `random.range(min, max)` with `min > max`, or its `f32` form unless
    /// `min <= max` and `max - min` is finite (so never with a NaN). The host's [VmRandom] throws an
    /// [IllegalArgumentException] instead.
    ///
    /// @since 0.1.0
    INVALID_ARGUMENT("invalid argument");

    private final String description;

    TrapKind(String description) {
        this.description = description;
    }

    /// Returns the description of this kind of trap, which is also the message of a [ScriptTrap] of this kind.
    ///
    /// @return a short lower-case description, such as `integer division by zero`
    /// @since 0.1.0
    public String description() {
        return description;
    }
}
