package be.imgn.script.internal.runtime.support;

import org.jspecify.annotations.Nullable;

/// The test-only borrow checker (milestone 5 design 13, plan refinement 6): code compiled with it records the version
/// of a borrowed reference's storage when it reads the reference ([#read(ColumnStorage)]), and checks at the
/// reference's last use that the storage is still held at that version ([#check(ColumnStorage, int, int, int)]);
/// an owned reference's last use checks that its storage is still held ([#held(ColumnStorage, int)]). Each in-place
/// change advances the version ([#changed(ColumnStorage)]). A failed check is a bug of the compiler's counting rules,
/// reported as an [AssertionError] naming the lines involved.
///
/// Production code is compiled without it, and contains none of these calls.
public final class BorrowChecks {

    /// The version a live loop records for the storage it iterates (design 3.1 rule 4), which the alias writes of
    /// the enclosing `for var` change by design: [#check(ColumnStorage, int, int, int)] accepts any version for it.
    public static final int LIVE_VERSION = Integer.MIN_VALUE;

    private BorrowChecks() {}

    /// Returns the version of `storage`, read with a borrowed reference to it; `0` for `null`.
    public static int read(@Nullable ColumnStorage storage) {
        return storage == null ? 0 : storage.version();
    }

    /// Checks, at the last use on line `useLine` of a borrowed reference to `storage` read on line `readLine` at
    /// version `version`, that the storage is still held and unchanged (any version passes for [#LIVE_VERSION]).
    /// Does nothing for `null`.
    ///
    /// @throws AssertionError if the storage has no holder left, or its version changed
    public static void check(@Nullable ColumnStorage storage, int version, int readLine, int useLine) {
        if (storage == null) {
            return;
        }
        if (!isHeld(storage)) {
            throw new AssertionError("borrow check: the collection read on line "
                    .concat(Integer.toString(readLine))
                    .concat(" was released before its use on line ")
                    .concat(Integer.toString(useLine)));
        }
        if (version != LIVE_VERSION && storage.version() != version) {
            throw new AssertionError("borrow check: the collection read on line "
                    .concat(Integer.toString(readLine))
                    .concat(" was changed before its use on line ")
                    .concat(Integer.toString(useLine)));
        }
    }

    /// Checks, at the last use on line `useLine` of an owned reference to `storage`, that the storage is still held.
    /// Does nothing for `null`.
    ///
    /// @throws AssertionError if the storage has no holder left
    public static void held(@Nullable ColumnStorage storage, int useLine) {
        if (storage != null && !isHeld(storage)) {
            throw new AssertionError("borrow check: the collection used on line "
                    .concat(Integer.toString(useLine))
                    .concat(" was released before that use"));
        }
    }

    /// Advances the version of `storage`, which code just changed in place. Does nothing for `null`.
    public static void changed(@Nullable ColumnStorage storage) {
        if (storage != null) {
            storage.advanceVersion();
        }
    }

    private static boolean isHeld(ColumnStorage storage) {
        return storage.isImmortal() || storage.holders() > 0;
    }
}
