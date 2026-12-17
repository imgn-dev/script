package be.imgn.script.internal.runtime.support;

import be.imgn.script.internal.runtime.VmCounts;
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

    /// The [#frozenBytes()] of a frozen copy not measured yet.
    private static final long UNMEASURED = -1;

    private int holders;
    private int version;
    private @Nullable Counted next;

    /// The bytes this object counts per reference in a VM's size if it is a frozen copy (milestone 8 design VS1,
    /// VS3): its deep size, [#UNMEASURED] until first needed; 0 for every object that is no frozen copy.
    private long frozenBytes;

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

    /// Makes this object a frozen copy (milestone 6 design 5.2), or the immortal storage a load builds for one: an
    /// immortal object that holds data, which a VM's size counts per reference by its deep size (milestone 8
    /// design VS3).
    final void markFrozen() {
        frozenBytes = UNMEASURED;
    }

    /// Returns whether this object is a frozen copy ([#markFrozen()]).
    public final boolean isFrozen() {
        return frozenBytes != 0;
    }

    /// Returns the deep size of this frozen copy (milestone 8 design VS1): the bytes of every frozen copy it
    /// reaches, itself included, each once, measured when first needed; a frozen copy never changes. 0 for an
    /// object that is no frozen copy.
    public final long frozenBytes() {
        if (frozenBytes == UNMEASURED) {
            frozenBytes = VmCounts.deepSize(this);
        }
        return frozenBytes;
    }

    /// Returns the bytes of this object in the model of a VM's size (milestone 8 design VS1): its own, its
    /// elements' or captures', and what each of their references counts ([Meter#referenceBytes(Object)]): a
    /// string's bytes, a frozen copy's deep size; not the mortal counted objects it holds, which count their own.
    public abstract long sizeBytes();

    /// Returns the bytes of this object as [#sizeBytes()] does, except the frozen copies it references: what a
    /// frozen copy adds to the deep size of one that reaches it, which counts each frozen copy once.
    public abstract long ownBytes();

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

    /// Removes one holder from each counted object of `held`, references that a holder which is not a
    /// counted object holds (a coroutine's frame, milestone 10 design 4.3), and clears them; then releases
    /// what each object that lost its last holder holds, through the work list of
    /// [#releaseContents(Counted)]. Its other references are cleared too.
    static void releaseAll(@Nullable Object[] held) {
        @Nullable Counted chain = null;
        for (var index = 0; index < held.length; index++) {
            chain = dropHeld(held[index], chain);
            held[index] = null;
        }
        if (chain != null) {
            releaseContents(chain);
        }
    }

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
