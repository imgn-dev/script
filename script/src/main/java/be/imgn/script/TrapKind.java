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
    /// [IllegalArgumentException] instead. Also `Array.filled(n, v)` or `List.filled(n, v)` with a negative length
    /// `n`.
    ///
    /// @since 0.1.0
    INVALID_ARGUMENT("invalid argument"),

    /// A checked conversion between `i32` and a Java primitive that is not a script type was given a value that
    /// does not fit: `i32.fromLong` of a `long` outside the range of `i32`, or `i32.toShort`, `i32.toByte` or
    /// `i32.toChar` of an `i32` outside the range of a Java `short`, `byte` or `char`.
    ///
    /// @since 0.1.0
    CONVERSION_OUT_OF_RANGE("conversion out of range"),

    /// A collection that a `for var` loop iterates was about to change its length or be replaced: `add`,
    /// `removeLast` or another method that changes the length, an assignment to the variable or field that
    /// holds it, or the store of an element or a field that would replace it, while a `for var` loop pins it.
    /// Writing its elements is allowed. The trap is raised before anything changes, at the line of the change,
    /// which may be in a function that the loop's body called.
    ///
    /// @since 0.1.0
    COLLECTION_MODIFIED_DURING_ITERATION("collection modified during iteration"),

    /// A collection that a `for var` loop iterates, lent to a function, a loop or another operation for its
    /// duration instead of being copied, was about to change: an element write, a method that changes it, an
    /// assignment, a change of a collection inside it, or the start of a `for var` loop over it that is not empty.
    /// The trap is raised before anything changes, at the line of the change.
    ///
    /// @since 0.1.0
    COLLECTION_BORROWED("collection is borrowed"),

    /// An array or a list was about to exceed the maximum length, the largest array the JVM allocates
    /// ([Integer#MAX_VALUE] - 8): an `add` or an `insert` on a list of that length, or `Array.filled(n, v)` or
    /// `List.filled(n, v)` with a larger `n`; or a map was about to exceed 2^29 entries, through an insertion of a
    /// new key. The trap is raised before anything changes.
    ///
    /// @since 0.1.0
    COLLECTION_TOO_LARGE("collection too large"),

    /// A map was read at a key it does not hold: `map[key]` read, or updated with a compound assignment
    /// (`map[key] += 1`) or through a field (`map[key].hp = 0`). `map.get(key)`, `map.contains(key)`,
    /// `map.remove(key)` and `map[key] = v` never raise it. The trap is raised before anything changes.
    ///
    /// @since 0.1.0
    KEY_NOT_FOUND("key not found"),

    /// A function that is not available was called, from a script or from Java: a function value of a module whose
    /// installation failed, whose functions never existed (milestone 6 design 2.5); a value that the migration of
    /// a restore or reload made unavailable, or that a save held unavailable; or, after a reload, a function value
    /// only Java holds, a call site of a `Vm.function` handle or a published path whose function the reload
    /// removed, or whose layout or lambda body it changed (milestone 7 design 11.2). The trap names the module of
    /// that function ([ScriptTrap#moduleName()]), and its innermost script frame is the line of the call through
    /// the value, if a script made it.
    ///
    /// @since 0.1.0
    FUNCTION_UNAVAILABLE("function unavailable");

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
