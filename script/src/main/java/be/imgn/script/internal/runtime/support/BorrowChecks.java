package be.imgn.script.internal.runtime.support;

import org.jspecify.annotations.Nullable;

/// The test-only borrow checker (milestone 5 design 13, plan refinement 6): code compiled with it records the version
/// of a borrowed reference's storage when it reads the reference ([#read(ColumnStorage)]), and checks at the
/// reference's last use that the storage is still held at that version ([#check(ColumnStorage, int, int, int)]);
/// an owned reference's last use checks that its storage is still held ([#held(ColumnStorage, int)]). Each in-place
/// change advances the version ([#changed(ColumnStorage)]). A failed check is a bug of the compiler's counting rules,
/// reported as an [AssertionError] naming the lines involved. Each method has an overload per storage class, which
/// generated code calls with the class it holds.
///
/// Function values are checked alike (milestone 6 design 3), though their version never advances, since they
/// never change: a borrowed one must still be held at its last use, a scoped one still on the arena. Their
/// captures are immutable too, so the checker records, when a lambda's value is created, the version of each
/// collection it captures ([#recordCaptures(FunctionValue)]), and checks it at each read of the capture
/// ([#checkCapture(FunctionValue, int, int)]): an advance means a missed retain or protection (plan refinement
/// 10).
///
/// Production code is compiled without it, and contains none of these calls.
public final class BorrowChecks {

    /// The version a live loop records for the storage it iterates (design 3.1 rule 4), which the alias writes of
    /// the enclosing `for var` change by design: [#check(ColumnStorage, int, int, int)] accepts any version for it.
    public static final int LIVE_VERSION = Integer.MIN_VALUE;

    private BorrowChecks() {}

    /// Returns the version of `storage`, read with a borrowed reference to it; `0` for `null`.
    public static int read(@Nullable ColumnStorage storage) {
        return versionOf(storage);
    }

    /// Returns the version of `storage`, a map, as [#read(ColumnStorage)] does.
    public static int read(@Nullable MapStorage storage) {
        return versionOf(storage);
    }

    /// Returns the version of `value`, read with a borrowed reference to it; `0` for `null`.
    public static int read(@Nullable FunctionValue value) {
        return versionOf(value);
    }

    /// Checks, at the last use on line `useLine` of a borrowed reference to `storage` read on line `readLine` at
    /// version `version`, that the storage is still held and unchanged (any version passes for [#LIVE_VERSION]).
    /// Does nothing for `null`.
    ///
    /// @throws AssertionError if the storage has no holder left, or its version changed
    public static void check(@Nullable ColumnStorage storage, int version, int readLine, int useLine) {
        checkCounted(storage, version, readLine, useLine);
    }

    /// Checks a borrowed reference to `storage`, a map, as [#check(ColumnStorage, int, int, int)] does.
    ///
    /// @throws AssertionError if the map has no holder left, or its version changed
    public static void check(@Nullable MapStorage storage, int version, int readLine, int useLine) {
        checkCounted(storage, version, readLine, useLine);
    }

    /// Checks, at the last use on line `useLine` of a borrowed reference to `value` read on line `readLine` at
    /// version `version`, that the value is still held, or still on the arena if it is scoped. Does nothing for
    /// `null`.
    ///
    /// @throws AssertionError if the value has no holder left, or was popped from the arena
    public static void check(@Nullable FunctionValue value, int version, int readLine, int useLine) {
        checkCounted(value, version, readLine, useLine);
    }

    /// Checks, at the last use on line `useLine` of an owned reference to `storage`, that the storage is still held.
    /// Does nothing for `null`.
    ///
    /// @throws AssertionError if the storage has no holder left
    public static void held(@Nullable ColumnStorage storage, int useLine) {
        checkHeld(storage, useLine);
    }

    /// Checks an owned reference to `storage`, a map, as [#held(ColumnStorage, int)] does.
    ///
    /// @throws AssertionError if the map has no holder left
    public static void held(@Nullable MapStorage storage, int useLine) {
        checkHeld(storage, useLine);
    }

    /// Checks, at the last use on line `useLine` of an owned reference to `value`, that the value is still
    /// held. Does nothing for `null`.
    ///
    /// @throws AssertionError if the value has no holder left
    public static void held(@Nullable FunctionValue value, int useLine) {
        checkHeld(value, useLine);
    }

    /// Records the version of each counted capture of `value`, a lambda's value just created (plan refinement
    /// 10).
    public static void recordCaptures(FunctionValue value) {
        value.recordCaptureVersions();
    }

    /// Checks, at the read on line `line` of the counted reference capture `capture` of `value`, that what it
    /// holds is still held and at the version [#recordCaptures(FunctionValue)] recorded: captures are
    /// immutable.
    ///
    /// @throws AssertionError if the captured object has no holder left or changed, if the versions were not
    ///     recorded, or if the value was popped from the arena
    public static void checkCapture(FunctionValue value, int capture, int line) {
        var held = value.referenceCapture(capture);
        var versions = value.captureVersions();
        if (versions == null) {
            throw new AssertionError("borrow check: the captures of "
                    .concat(value.slot().displayText())
                    .concat(" were not recorded when the value was created"));
        }
        if (held instanceof Counted counted && (!isHeld(counted) || counted.version() != versions[capture])) {
            throw new AssertionError("borrow check: capture '"
                    .concat(value.slot().layout().referenceName(capture))
                    .concat("' of ")
                    .concat(value.slot().displayText())
                    .concat(" was released or changed before its read on line ")
                    .concat(Integer.toString(line)));
        }
    }

    /// Advances the version of `storage`, which code just changed in place. Does nothing for `null`.
    public static void changed(@Nullable ColumnStorage storage) {
        advance(storage);
    }

    /// Advances the version of `storage`, a map, as [#changed(ColumnStorage)] does.
    public static void changed(@Nullable MapStorage storage) {
        advance(storage);
    }

    /// Checks, at a suspension of `frame` on line `line` (milestone 10 design 4.3), that its call left nothing on
    /// the pin stack: no pin, loan or protection outlives a call from the host, and the coroutine resumes in
    /// another.
    ///
    /// @throws AssertionError if the pin stack is deeper than when the call began
    public static void checkSuspension(CoroutineFrame frame, int line) {
        if (frame.pinStackDepth() != frame.pinDepthAtRun()) {
            throw new AssertionError("borrow check: the suspension on line "
                    .concat(Integer.toString(line))
                    .concat(" leaves entries of its call on the pin stack"));
        }
    }

    private static int versionOf(@Nullable Counted counted) {
        return counted == null ? 0 : counted.version();
    }

    private static void checkCounted(@Nullable Counted counted, int version, int readLine, int useLine) {
        if (counted == null) {
            return;
        }
        if (!isHeld(counted)) {
            throw new AssertionError("borrow check: the "
                    .concat(kindOf(counted))
                    .concat(" read on line ")
                    .concat(Integer.toString(readLine))
                    .concat(" was released before its use on line ")
                    .concat(Integer.toString(useLine)));
        }
        if (version != LIVE_VERSION && counted.version() != version) {
            throw new AssertionError("borrow check: the collection read on line "
                    .concat(Integer.toString(readLine))
                    .concat(" was changed before its use on line ")
                    .concat(Integer.toString(useLine)));
        }
    }

    private static void checkHeld(@Nullable Counted counted, int useLine) {
        if (counted != null && !isHeld(counted)) {
            throw new AssertionError("borrow check: the "
                    .concat(kindOf(counted))
                    .concat(" used on line ")
                    .concat(Integer.toString(useLine))
                    .concat(" was released before that use"));
        }
    }

    private static void advance(@Nullable Storage storage) {
        if (storage != null) {
            storage.advanceVersion();
        }
    }

    /// Returns whether `counted` is still held: an immortal or held storage, an immortal or held function
    /// value, or a scoped one still on the arena.
    ///
    /// @throws AssertionError the poison error of a function value popped from the arena
    private static boolean isHeld(Counted counted) {
        if (counted instanceof Storage storage) {
            return storage.isImmortal() || storage.holders() > 0;
        }
        var value = (FunctionValue) counted;
        if (value.isPopped()) {
            throw FunctionValue.poisonError(value);
        }
        return value.holders() > 0 || value.isScoped();
    }

    private static String kindOf(Counted counted) {
        return counted instanceof Storage ? "collection" : "function value";
    }
}
