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

    /// A host function, or a method or constructor of a Java class the engine declares, threw an [Exception]
    /// that the host did not map to a result; or an accessor of a record that a Java method returned or a Java
    /// field held threw one while the record was copied into a struct; or the canonical constructor of a record
    /// threw one while a struct passed to a Java method or constructor, or stored in a Java field, was copied into
    /// it. The trap's cause is the exception; its script stack trace is that of the script call, field read or
    /// field write, whose line is the innermost frame, whatever the exception's own stack trace (which can be
    /// empty).
    ///
    /// A [ScriptTrap] thrown by a host function or a Java method, such as one raised by script code it called, is
    /// not wrapped: it passes through unchanged. An [Error] is not caught: it reaches the host as it is, except a
    /// stack overflow ([#CALL_DEPTH_EXCEEDED]).
    ///
    /// @since 0.1.0
    JAVA_EXCEPTION("java exception"),

    /// A host function returned `null` for a `string` or a Java class type, or a Java method returned `null`, or a
    /// Java field held `null`, under a type declared non-null, or a record from Java has a component that is
    /// `null` although declared non-null: no non-null script value can be `null`. The trap is raised right after
    /// the call, the field read or the component's accessor, at the line of the call or field read in the script.
    ///
    /// @since 0.1.0
    JAVA_RETURNED_NULL("java returned null"),

    /// A function of `random` was called with an argument outside its domain: `random.nextI32(bound)` with
    /// `bound <= 0`, the `i32` form of `random.range(min, max)` with `min > max`, or its `f32` form unless
    /// `min <= max` and `max - min` is finite (so never with a NaN). The host's [VmRandom] throws an
    /// [IllegalArgumentException] instead.
    ///
    /// @since 0.1.0
    INVALID_ARGUMENT("invalid argument"),

    /// A checked conversion between `i32` and a Java primitive that is not a script type was given a value that
    /// does not fit: `i32.fromLong` of a `long` outside the range of `i32`, or `i32.toShort`, `i32.toByte` or
    /// `i32.toChar` of an `i32` outside the range of a Java `short`, `byte` or `char`.
    ///
    /// @since 0.1.0
    CONVERSION_OUT_OF_RANGE("conversion out of range");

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
