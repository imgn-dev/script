package be.imgn.script.internal.runtime.support;

import be.imgn.script.internal.runtime.ScriptStacks;
import java.lang.invoke.MethodHandle;
import java.util.Arrays;
import org.jspecify.annotations.Nullable;

/// A function value (milestone 6 design 2.1): its [FunctionSlot], whose target a call invokes, and its
/// captures, an `int[]`, a `float[]`, a `long[]` and an `Object[]`, each allocated only when its kind has a capture.
/// Values
/// are immutable (design F2): generated code writes the captures of a new value with the `init` methods before
/// anything else sees it, and reads them in the lambda's body with the capture accessors.
///
/// A function value is a counted object ([Counted]) whose `holders` encodes its state (design F11 rule 9):
///
/// - **mortal**, from 1 to [Integer#MAX_VALUE] - 1: a value whose layout has a counted capture, held by that
///   many counted references (design F4); when the last is released it releases its counted captures (F5);
/// - **immortal**, [Integer#MAX_VALUE]: a value without counted captures (F3), which retains, releases and
///   protections leave as it is;
/// - **scoped**, a reserved negative value: an object of the VM's arena ([PinStack#pushScoped(FunctionSlot)]),
///   borrowed for one script call, never counted; a retain copies it to the heap (F11 rule 5);
/// - **popped**, another negative value, only under the borrow checker: a scoped value whose arena entry was
///   popped, given a poison slot so that every later use throws an [AssertionError] (F11 rule 8).
///
/// A retain, a release and a protection take a `null` test and one unsigned comparison of `holders` against the
/// mortal range on the common, mortal path; every other state takes a slow path. A mortal value never becomes
/// immortal by a retain: a retain that would bring `holders` to [Integer#MAX_VALUE] returns a heap copy instead
/// (F3), which nothing can tell apart, since values are immutable. A protection cannot return a copy: the one
/// of a value with [Integer#MAX_VALUE] - 1 holders makes it immortal, as R7 makes a storage.
///
/// The methods generated code calls are on the allowlist; the other public methods are for the runtime.
public final class FunctionValue extends Counted {

    /// The holders of a scoped value, an object of the arena.
    static final int SCOPED_HOLDERS = Integer.MIN_VALUE;

    /// The holders of a popped scoped value, under the borrow checker.
    static final int POPPED_HOLDERS = Integer.MIN_VALUE + 1;

    /// The most holders a mortal value has: a retain that would add one more copies it.
    static final int MOST_MORTAL_HOLDERS = IMMORTAL_HOLDERS - 1;

    /// The holders, minus 1 and compared unsigned, that a retain increments in place: 1 to [Integer#MAX_VALUE]
    /// - 2.
    private static final int RETAINED_IN_PLACE = MOST_MORTAL_HOLDERS - 1;

    /// The holders, minus 1 and compared unsigned, of a counted value, which a release decrements and a
    /// protection increments: 1 to [Integer#MAX_VALUE] - 1.
    private static final int COUNTED = MOST_MORTAL_HOLDERS;

    private FunctionSlot slot;
    private int @Nullable [] ints;
    private float @Nullable [] floats;
    private long @Nullable [] longs;
    private @Nullable Object @Nullable [] references;

    /// The index of the arena object, while it is scoped.
    private int arenaIndex;

    /// Under the borrow checker, the version of each counted reference capture when the value was created.
    private int @Nullable [] captureVersions;

    FunctionValue(FunctionSlot slot, int holders) {
        super(holders);
        this.slot = slot;
        var layout = slot.layout();
        this.ints = layout.intCount() == 0 ? null : new int[layout.intCount()];
        this.floats = layout.floatCount() == 0 ? null : new float[layout.floatCount()];
        this.longs = layout.longCount() == 0 ? null : new long[layout.longCount()];
        this.references = layout.referenceCount() == 0 ? null : new Object[layout.referenceCount()];
    }

    /// Returns the method handle a call through this value invokes, with the value as its first argument
    /// (design 2.3).
    public MethodHandle target() {
        return slot.target();
    }

    /// Returns the `int` capture `capture` (an `i32`, a `bool`, a tag or an `int` pool slot).
    public int intCapture(int capture) {
        return intArray()[capture];
    }

    public float floatCapture(int capture) {
        return floatArray()[capture];
    }

    public long longCapture(int capture) {
        return longArray()[capture];
    }

    /// Returns the reference capture `capture`, which generated code casts to its class. A counted one is
    /// borrowed from the value (design F6).
    public @Nullable Object referenceCapture(int capture) {
        return referenceArray()[capture];
    }

    /// Writes the `int` capture `capture` of a value being created (design F4).
    public void initInt(int capture, int value) {
        intArray()[capture] = value;
    }

    public void initFloat(int capture, float value) {
        floatArray()[capture] = value;
    }

    public void initLong(int capture, long value) {
        longArray()[capture] = value;
    }

    /// Writes the reference capture `capture` of a value being created: a counted one is moved in, owned (F4),
    /// or, for a scoped value, written uncounted (F11 rule 3).
    public void initReference(int capture, @Nullable Object value) {
        referenceArray()[capture] = value;
    }

    /// The metered twin of [#initReference(int, Object)] (milestone 8 design VS2): what the capture counts in the
    /// VM's size ([Meter#referenceBytes(Object)]: a string, a frozen copy), if the value is a heap value, is added
    /// first, trapping with `vm size exceeded` if it does not fit; a scoped value's captures are not state.
    public void initReferenceMetered(int capture, @Nullable Object value) {
        var bytes = Meter.referenceBytes(value);
        if (bytes > 0 && !isScoped()) {
            var meter = slot.meter();
            if (meter != null) {
                meter.grow(bytes);
            }
        }
        referenceArray()[capture] = value;
    }

    /// Returns the bytes of a value of capture layout `layout` besides what its references count (milestone 8
    /// design VS1).
    static long valueBytes(CaptureLayout layout) {
        var captures = layout.intCount() + layout.floatCount() + layout.longCount() + layout.referenceCount();
        return Meter.FUNCTION_VALUE_BYTES + (long) Meter.CAPTURE_BYTES * captures;
    }

    /// Returns the bytes this value holds in the model of the VM's size (milestone 8 design VS1): the value, its
    /// captures and what each reference capture counts. For the runtime.
    @Override
    public long sizeBytes() {
        return bytes(true);
    }

    @Override
    public long ownBytes() {
        return bytes(false);
    }

    /// Returns the bytes of the value and its captures, with the strings it captures, and with the frozen copies it
    /// captures if `withFrozenCopies`.
    private long bytes(boolean withFrozenCopies) {
        var layout = slot.layout();
        var bytes = valueBytes(layout);
        var captures = references;
        for (var index = 0; captures != null && index < layout.referenceCount(); index++) {
            var capture = captures[index];
            bytes += withFrozenCopies ? Meter.referenceBytes(capture) : Meter.stringBytes(capture);
        }
        return bytes;
    }

    /// Retains `value`, which a store is about to put into a counted reference (R1, F2), and returns what to
    /// store: `value` itself, one holder more; an immortal value unchanged; or a heap copy of a scoped value or
    /// of a value whose `holders` the retain would bring to [Integer#MAX_VALUE] (F3, F11 rule 5); `null` for
    /// `null`.
    ///
    /// @throws AssertionError if the value was released, or, under the borrow checker, popped from the arena
    public static @Nullable FunctionValue retain(@Nullable FunctionValue value) {
        RuntimeHooks.reach(RuntimeHooks.RETAIN);
        if (value == null) {
            return null;
        }
        var holders = value.holders();
        if (Integer.compareUnsigned(holders - 1, RETAINED_IN_PLACE) < 0) {
            value.setHolders(holders + 1);
            return value;
        }
        return retainOther(value);
    }

    /// Releases `value`, a counted reference that is dropped (R4, R5, R6), and returns `null`, which generated
    /// code stores into the reference's slot. A value whose `holders` reaches 0 releases its counted captures
    /// in turn (F5). An immortal value, and `null`, are left as they are.
    ///
    /// @throws AssertionError if the value is scoped (F11 rule 4), was released already, or was popped
    public static @Nullable FunctionValue release(@Nullable FunctionValue value) {
        RuntimeHooks.reach(RuntimeHooks.RELEASE);
        if (value != null) {
            value.removeHolder();
        }
        return null;
    }

    /// Returns the slot of the value: its function's, or a poison slot once popped.
    public FunctionSlot slot() {
        return slot;
    }

    /// Returns whether the value is mortal: counted, with `holders` below [Integer#MAX_VALUE] (0 once
    /// released).
    public boolean isMortal() {
        return holders() >= 0 && holders() < IMMORTAL_HOLDERS;
    }

    public boolean isImmortal() {
        return holders() == IMMORTAL_HOLDERS;
    }

    /// Returns whether the value is its slot's installation constant (design 2.2, F3): the one immortal value
    /// of a named function, a capture-free lambda or a published path, which a save writes as a reference to
    /// its function (milestone 7 design 4.2). For the runtime.
    public boolean isInstallationConstant() {
        return slot.isInstallationConstant(this);
    }

    /// Returns whether the value is an object of the arena, borrowed for a script call (design F11).
    public boolean isScoped() {
        return holders() == SCOPED_HOLDERS;
    }

    /// Returns whether the value is a scoped value popped from the arena, under the borrow checker.
    public boolean isPopped() {
        return holders() == POPPED_HOLDERS;
    }

    /// Sets the holders of this mortal value as the recount found them (design 3). The recount never calls it
    /// on another state.
    public void resetHolders(int foundHolders) {
        setHolders(foundHolders);
    }

    /// Returns whether a protection counts this value (F2): whether it is mortal and held.
    boolean isCounted() {
        return Integer.compareUnsigned(holders() - 1, COUNTED) < 0;
    }

    /// Adds the holder of a counting protection to this counted value.
    void addProtection() {
        setHolders(holders() + 1);
    }

    /// Checks that this value, which a protection does not count, may be used: an immortal or scoped value
    /// needs no protection (F2).
    ///
    /// @throws AssertionError if the value was released, or popped
    void checkUncountedProtection() {
        if (!isImmortal() && !isScoped()) {
            requireLive();
        }
    }

    /// Removes one holder: what [#release(FunctionValue)] does for a value that is not `null`.
    void removeHolder() {
        var holders = holders();
        if (Integer.compareUnsigned(holders - 1, COUNTED) < 0) {
            setHolders(holders - 1);
            if (holders == 1) {
                releaseContents(this);
            }
        } else if (holders != IMMORTAL_HOLDERS) {
            throw cannotRelease();
        }
    }

    @Override
    boolean dropHolder() {
        var holders = holders();
        if (Integer.compareUnsigned(holders - 1, COUNTED) >= 0) {
            return false;
        }
        setHolders(holders - 1);
        return holders == 1;
    }

    /// Removes one holder from each counted capture, this value having no holder left (F5), and, in a metered VM,
    /// takes its bytes from the VM's size.
    @Override
    @Nullable
    Counted releaseHeld(@Nullable Counted pending) {
        var meter = slot.meter();
        if (meter != null) {
            meter.shrink(sizeBytes());
        }
        var chain = pending;
        var layout = slot.layout();
        var captures = references;
        for (var index = 0; captures != null && index < layout.countedReferenceCount(); index++) {
            chain = dropHeld(captures[layout.countedReference(index)], chain);
        }
        return chain;
    }

    /// Retains `value`, which is not in the mortal range a retain increments in place.
    private static FunctionValue retainOther(FunctionValue value) {
        if (value.isImmortal()) {
            return value;
        }
        value.requireLive();
        return heapCopy(value);
    }

    /// Returns a heap copy of `source`, a scoped value or one a retain would saturate (F3, F11 rule 5): a new
    /// value of the same slot with the same scalar captures, each counted capture retained, mortal with one
    /// holder or immortal by F3. A scoped value it captures (F11 rule 3), or a value a retain would saturate,
    /// is copied the same way, through a work list chained by `next`, so that a chain of scoped values
    /// capturing scoped values is copied without recursion. Out of line: kept apart from the retain, so that it
    /// stays small enough to inline.
    private static FunctionValue heapCopy(FunctionValue source) {
        RuntimeHooks.reach(RuntimeHooks.COPY);
        var first = source.shallowCopy();
        @Nullable Counted pending = first;
        while (pending != null) {
            var copy = (FunctionValue) pending;
            pending = copy.next();
            copy.setNext(null);
            pending = copy.retainCopiedCaptures(pending);
        }
        return first;
    }

    /// Returns a new heap value of this value's slot with the same captures, none retained yet; it records the
    /// versions of its captures once they are, if this value recorded its own. In a metered VM, its
    /// bytes are added to the VM's size first.
    private FunctionValue shallowCopy() {
        var meter = slot.meter();
        if (meter != null) {
            meter.allocate(valueBytes(slot.layout()));
            if (slot.holdersOfNewValue() == 1) {
                meter.grow(sizeBytes());
            }
        }
        RuntimeHooks.reach(RuntimeHooks.ALLOCATION);
        var layout = slot.layout();
        var copy = new FunctionValue(slot, slot.holdersOfNewValue());
        copyCaptures(ints, copy.ints, layout.intCount());
        copyCaptures(floats, copy.floats, layout.floatCount());
        copyCaptures(longs, copy.longs, layout.longCount());
        copyCaptures(references, copy.references, layout.referenceCount());
        copy.captureVersions = captureVersions;
        return copy;
    }

    /// Copies the first `count` captures of `source` into `target`, both arrays of one kind, each `null` only
    /// when `count` is 0.
    private static void copyCaptures(@Nullable Object source, @Nullable Object target, int count) {
        if (count > 0) {
            System.arraycopy(source, 0, target, 0, count);
        }
    }

    /// Retains each counted capture of this new heap copy (R1): a scoped value, or one a retain would saturate,
    /// is replaced by a shallow copy chained in front of `pending`, whose captures the work list retains in
    /// turn. Returns the chain.
    private @Nullable Counted retainCopiedCaptures(@Nullable Counted pending) {
        var chain = pending;
        var layout = slot.layout();
        var captures = references;
        for (var index = 0; captures != null && index < layout.countedReferenceCount(); index++) {
            var capture = layout.countedReference(index);
            if (captures[capture] instanceof FunctionValue held && held.needsHeapCopy()) {
                var copy = held.shallowCopy();
                captures[capture] = copy;
                copy.setNext(chain);
                chain = copy;
            } else {
                captures[capture] = Storage.retainEntry(captures[capture]);
            }
        }
        if (captureVersions != null) {
            recordCaptureVersions();
        }
        return chain;
    }

    /// Returns whether a retain of this value copies it: whether it is scoped or has the most holders of a
    /// mortal value.
    private boolean needsHeapCopy() {
        return isScoped() || holders() == MOST_MORTAL_HOLDERS;
    }

    /// Counts the `count` elements of a new storage's `column` that [ColumnStorage#fill()] made copies of its
    /// element 0, a function value, once each (R1): an immortal value is left as it is, and when the holders
    /// would pass the most a mortal value has, the elements beyond hold heap copies of it instead (F3).
    static void addFilledHolders(@Nullable Object[] column, int count) {
        var value = (FunctionValue) column[0];
        if (value == null || !value.isCounted()) {
            return;
        }
        var room = (long) MOST_MORTAL_HOLDERS - value.holders();
        if (count <= room) {
            value.setHolders(value.holders() + count);
        } else {
            value.setHolders(MOST_MORTAL_HOLDERS);
            for (var entry = (int) room; entry < count; entry++) {
                column[entry] = heapCopy(value);
            }
        }
    }

    @Override
    boolean freezesAsItIs() {
        return isImmortal() && !slot.layout().hasCountedCaptures();
    }

    /// Returns a new immortal value of this value's slot with the same captures, none retained, for freezing: its
    /// counted captures are replaced next by their frozen copies (milestone 6 design 5.2).
    ///
    /// @throws AssertionError if the value was released, or, under the borrow checker, popped from the arena
    @Override
    FunctionValue frozenShell() {
        requireUsable();
        RuntimeHooks.reach(RuntimeHooks.FREEZE);
        var layout = slot.layout();
        var meter = slot.meter();
        if (meter != null) {
            meter.allocate(valueBytes(layout));
        }
        RuntimeHooks.reach(RuntimeHooks.ALLOCATION);
        var copy = new FunctionValue(slot, IMMORTAL_HOLDERS);
        copyCaptures(ints, copy.ints, layout.intCount());
        copyCaptures(floats, copy.floats, layout.floatCount());
        copyCaptures(longs, copy.longs, layout.longCount());
        copyCaptures(references, copy.references, layout.referenceCount());
        copy.captureVersions = captureVersions;
        copy.markFrozen();
        return copy;
    }

    /// Replaces each counted capture of this frozen copy by its frozen form, then records the versions of the
    /// captures again, if the original recorded its own, for the borrow checker's checks of the calls Java makes.
    @Override
    void freezeHeld(Freezing freezing) {
        var layout = slot.layout();
        var captures = references;
        for (var index = 0; captures != null && index < layout.countedReferenceCount(); index++) {
            var capture = layout.countedReference(index);
            captures[capture] = freezing.frozen(captures[capture]);
        }
        if (captureVersions != null) {
            recordCaptureVersions();
        }
    }

    /// Checks that this value may be read: a value with holders, an immortal one or a scoped one still on the
    /// arena. A passing to Java reads the slot and the captures directly, so it checks first.
    ///
    /// @throws AssertionError if the value was released, or, under the borrow checker, popped from the arena
    void requireUsable() {
        if (isPopped() || holders() == 0) {
            requireLive();
        }
    }

    /// Returns a new arena object of slot `slot`, scoped, with captures for its layout (F11 rule 2).
    static FunctionValue arenaObject(FunctionSlot slot) {
        return new FunctionValue(slot, SCOPED_HOLDERS);
    }

    /// Grows the capture arrays of this arena object that are too small for `layout`, before the object is
    /// taken (F11 rule 2): the arrays keep their largest size, so that a reused object allocates nothing.
    void fitCaptures(CaptureLayout layout) {
        if (layout.intCount() > lengthOf(ints)) {
            RuntimeHooks.reach(RuntimeHooks.ALLOCATION);
            ints = new int[layout.intCount()];
        }
        if (layout.floatCount() > lengthOf(floats)) {
            RuntimeHooks.reach(RuntimeHooks.ALLOCATION);
            floats = new float[layout.floatCount()];
        }
        if (layout.longCount() > lengthOf(longs)) {
            RuntimeHooks.reach(RuntimeHooks.ALLOCATION);
            longs = new long[layout.longCount()];
        }
        var referenceCount = layout.referenceCount();
        var current = references;
        if (referenceCount > (current == null ? 0 : current.length)) {
            RuntimeHooks.reach(RuntimeHooks.ALLOCATION);
            references = new Object[referenceCount];
        }
    }

    private static int lengthOf(@Nullable Object array) {
        if (array instanceof int[] values) {
            return values.length;
        }
        if (array instanceof long[] values) {
            return values.length;
        }
        return array instanceof float[] values ? values.length : 0;
    }

    /// Makes this arena object, which [#fitCaptures(CaptureLayout)] fitted, the scoped value of slot `slot` at
    /// arena index `index`.
    void takeScoped(FunctionSlot newSlot, int index) {
        slot = newSlot;
        arenaIndex = index;
        captureVersions = null;
        setHolders(SCOPED_HOLDERS);
    }

    int arenaIndex() {
        return arenaIndex;
    }

    /// Clears the reference captures of this arena object, popped for reuse, so that the arena keeps nothing
    /// alive (F11 rule 2).
    void clearReferenceCaptures() {
        var captures = references;
        if (captures != null) {
            Arrays.fill(captures, 0, slot.layout().referenceCount(), null);
        }
    }

    /// Marks this arena object popped and poisons it, under the borrow checker (F11 rule 8): its slot becomes a
    /// poison slot that remembers `poppedAt`, and its captures go, so that a call, a capture read, a retain or
    /// a protection throws the poison error.
    void poison(Throwable poppedAt) {
        slot = slot.poisoned(poppedAt);
        ints = null;
        floats = null;
        longs = null;
        references = null;
        captureVersions = null;
        setHolders(POPPED_HOLDERS);
    }

    /// Records the version of each counted capture, for the borrow checker's capture checks (plan refinement
    /// 10).
    void recordCaptureVersions() {
        var layout = slot.layout();
        var versions = new int[layout.referenceCount()];
        var captures = references;
        for (var index = 0; captures != null && index < layout.countedReferenceCount(); index++) {
            var capture = layout.countedReference(index);
            if (captures[capture] instanceof Counted held) {
                versions[capture] = held.version();
            }
        }
        captureVersions = versions;
    }

    /// Returns the versions [#recordCaptureVersions()] recorded; `null` if it was not called.
    int @Nullable [] captureVersions() {
        return captureVersions;
    }

    /// Throws the error of a use of this value in a state that forbids it: the poison error of a popped value,
    /// or an error naming a value released already.
    void requireLive() {
        if (isPopped()) {
            throw poisonError(this);
        }
        if (holders() == 0) {
            throw new AssertionError("a function value of "
                    .concat(slot.displayText())
                    .concat(" was used after its last holder released it"));
        }
    }

    private AssertionError cannotRelease() {
        requireLive();
        return new AssertionError("a scoped function value of "
                .concat(slot.displayText())
                .concat(" was released: a scoped value is borrowed, never owned"));
    }

    /// Returns the error a use of the popped scoped value `value` throws (F11 rule 8): it names the function
    /// and the line of the script frame where the value's arena entry was popped, whose stack trace is its
    /// cause. The target of a poison slot calls it.
    static AssertionError poisonError(FunctionValue value) {
        var poppedAt = value.slot.poppedAt();
        var message = "borrow check: a scoped value of "
                .concat(value.slot.displayText())
                .concat(" was used after its arena entry was popped")
                .concat(poppedLine(poppedAt));
        return new AssertionError(message, poppedAt);
    }

    /// Returns ` on line N`, the line of the innermost script frame of `poppedAt`, a call site's method left out
    /// (design 5.20.4), or an empty text if it has none.
    private static String poppedLine(@Nullable Throwable poppedAt) {
        if (poppedAt == null) {
            return "";
        }
        for (var element : poppedAt.getStackTrace()) {
            var loaderName = element.getClassLoaderName();
            if (loaderName != null
                    && loaderName.startsWith(ScriptStacks.LOADER_NAME_PREFIX)
                    && !element.getMethodName().startsWith(ScriptStacks.SITE_METHOD_PREFIX)) {
                return " on line ".concat(Integer.toString(element.getLineNumber()));
            }
        }
        return "";
    }

    private int[] intArray() {
        var captures = ints;
        if (captures == null) {
            throw missingCaptures();
        }
        return captures;
    }

    private float[] floatArray() {
        var captures = floats;
        if (captures == null) {
            throw missingCaptures();
        }
        return captures;
    }

    private long[] longArray() {
        var captures = longs;
        if (captures == null) {
            throw missingCaptures();
        }
        return captures;
    }

    private @Nullable Object[] referenceArray() {
        var captures = references;
        if (captures == null) {
            throw missingCaptures();
        }
        return captures;
    }

    /// Returns the error of a capture access on a value whose layout has no capture of that kind: the poison
    /// error of a popped value.
    private AssertionError missingCaptures() {
        if (isPopped()) {
            return poisonError(this);
        }
        return new AssertionError(
                "a function value of ".concat(slot.displayText()).concat(" has no such capture"));
    }
}
