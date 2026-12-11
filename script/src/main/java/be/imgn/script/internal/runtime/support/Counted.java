package be.imgn.script.internal.runtime.support;

import org.jspecify.annotations.Nullable;

/// What every counted object shares (milestone 6 design 3, 10.2): the storages of collections and the function
/// values, the two kinds of objects that counted references hold.
///
/// - **holders** is the exact number of counted references to the object (milestone 5 design 2.3). Each kind
///   encodes its immortality its own way: a storage with a flag beside [#IMMORTAL_HOLDERS] (R7), a function
///   value in `holders` alone, with its scoped and popped states (design F11 rule 9).
/// - **version** is read and advanced only by the test-only borrow checker ([BorrowChecks]); a function value's
///   never advances, since it never changes.
/// - **next** links the objects a release reaching 0 holders still has to walk (R6, F5), so that releasing
///   nested data neither recurses nor allocates, whichever kinds the chain mixes.
///
/// Generated code never names this class: every member it calls is declared by a concrete class with its own
/// types.
public abstract sealed class Counted permits Storage, FunctionValue {

    /// The holders of an immortal object (R7, F3).
    static final int IMMORTAL_HOLDERS = Integer.MAX_VALUE;

    private int holders;
    private int version;
    private @Nullable Counted next;

    Counted(int holders) {
        this.holders = holders;
    }

    public final int holders() {
        return holders;
    }

    final void setHolders(int newHolders) {
        holders = newHolders;
    }

    final int version() {
        return version;
    }

    final void advanceVersion() {
        version++;
    }

    final @Nullable Counted next() {
        return next;
    }

    final void setNext(@Nullable Counted newNext) {
        next = newNext;
    }

    /// Removes one holder, as a release walk does for an object a released one held, without releasing what it
    /// holds in turn; returns whether it has no holder left. An immortal object is left as it is.
    abstract boolean dropHolder();

    /// Removes one holder from each counted object this one holds, this one having no holder left; returns
    /// `pending` with each object that lost its last holder chained in front of it.
    abstract @Nullable Counted releaseHeld(@Nullable Counted pending);

    /// Returns whether freezing uses this object as it is (milestone 6 design 5.2, F8): it is immortal and holds no
    /// counted object, so that Java sharing it shares nothing mortal with the VM, nor anything of the arena.
    abstract boolean freezesAsItIs();

    /// Returns a new immortal copy of this object for freezing, whose counted entries are still this object's:
    /// [Freezing] then replaces each by its frozen copy ([#freezeHeld(Freezing)]). Retains nothing.
    abstract Counted frozenShell();

    /// Replaces each counted object this frozen copy holds by what `freezing` gives for it: itself if it freezes
    /// as it is, else its one frozen copy.
    abstract void freezeHeld(Freezing freezing);

    /// Releases what `first`, which has no holder left, holds, and what every object that loses its last holder
    /// that way holds, through a work list chained by `next`: neither recursion nor allocation, so a chain of
    /// any depth and of any mix of storages and function values is released (R6, F5). Kept apart from the
    /// releases generated code calls, so that they stay small enough for the JIT to inline.
    static void releaseContents(Counted first) {
        @Nullable Counted pending = first;
        while (pending != null) {
            var counted = pending;
            pending = counted.next;
            counted.next = null;
            pending = counted.releaseHeld(pending);
        }
    }

    /// Removes one holder from `held`, a value a released object held, if it is a counted object, and returns
    /// `chain` with it in front if it lost its last holder.
    static @Nullable Counted dropHeld(@Nullable Object held, @Nullable Counted chain) {
        if (held instanceof Counted counted && counted.dropHolder()) {
            counted.next = chain;
            return counted;
        }
        return chain;
    }
}
