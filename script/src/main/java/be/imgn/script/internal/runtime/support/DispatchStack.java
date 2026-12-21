package be.imgn.script.internal.runtime.support;

import be.imgn.script.internal.runtime.Timer;
import java.util.Arrays;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/// The records of a VM's running event dispatches that need one, innermost last (milestone 8 design ED2). A
/// dispatch of an unmetered VM in which no handler traps keeps none, so that it runs nearly what it ran before
/// metering existed: per handler, [EventRegistry#activeValue] reads the entry's live value instead of its value
/// and notes the entry's index in its registry, one `int`, which the trap path needs since the bridge tells it
/// neither the entry nor its value. A metered or timed dispatch pushes its record at
/// [EventRegistry#snapshot()]; any other pushes it at its first trap ([#ensureRecord]); either pops it at
/// [EventRegistry#finish(be.imgn.script.ScriptTrap)], and so does each method of the dispatch that lets a trap
/// out, which an outer dispatcher may catch. A dispatch's record is the top record of its registry's kind, since
/// the records of the dispatches it runs inside are popped before it goes on.
///
/// A **dispatch record** holds its registry; the nesting of host entries the dispatch began in, so that a host entry
/// a throwable leaves pops the records of the dispatches that began inside it; in a metered VM, the meter's depth
/// after the dispatch's own units, to which a handler's trap restores it (ED7); in a timed VM, the depth of the
/// timer's stack it found, which its end restores (milestone 9 design 4.3); the traps it kept and omitted
/// (ED4); and, by module index, how many handler traps it counted toward each module's allowance, a table cleared
/// lazily by the record's serial number, in which a module whose allowance or share is spent is blocked. A **save
/// record**, pushed when a dispatch begins while another dispatch of the same registry is calling a handler,
/// holds the index of the entry that one was calling and the version of the array it loops over, which the
/// registry gets back when the inner dispatch ends. A **tick record** (milestone 10 design 7.1) is the dispatch
/// record of a tick of the VM's [Scheduler], whose handlers are the coroutines it resumes: it has no registry, and
/// its table counts traps, and its shares are granted, by each coroutine's starting module.
///
/// The stack also holds the VM's disabled flags by module index (ED3), the flag that grants per-module shares to the
/// next dispatch, set by a host raise's entry (ED2), and the shares of the one dispatch that grants them (ED1): at
/// most one runs, since only an outermost host raise, or one a transaction's action makes directly, grants them.
/// Each registry's attention field counts the disabled modules and its running dispatch records that blocked a
/// module: in an unmetered VM, its entries' live values are their values only while it is 0, and `null`
/// otherwise, when [EventRegistry#activeValue] looks further, as it always does in a metered VM.
///
/// Used on the VM's thread only.
public final class DispatchStack {

    /// The records a new stack has room for before it grows.
    private static final int INITIAL_RECORDS = 8;

    /// The handler traps a dispatch counts toward one module's allowance before it skips its handlers (ED4).
    private static final int ALLOWANCE = 8;

    /// The count of a blocked module in a record's table: its allowance or its share is spent.
    private static final int BLOCKED = Integer.MAX_VALUE;

    /// The later traps a dispatch without a listener keeps as suppressed exceptions of its first one (ED4).
    private static final int KEPT_TRAPS = 63;

    /// The timer's depth of a record that has none: a save record's, or any record of an untimed VM.
    private static final int NOT_TIMED = -1;

    /// The VM's meter, `null` in an unmetered VM.
    private final @Nullable Meter meter;

    /// The VM's timer, `null` in a VM of an untimed engine (milestone 9 design 4.3).
    private final @Nullable Timer vmTimer;

    /// The VM's timer while its timing is on, `null` while it is off or in a VM of an untimed engine.
    private @Nullable Timer timer;

    private int[] depths = new int[INITIAL_RECORDS];

    /// The depth of the timer's stack each dispatch record found, [#NOT_TIMED] for none.
    private int[] timerDepths = new int[INITIAL_RECORDS];
    private int[] nestings = new int[INITIAL_RECORDS];
    /// Each record's registry, `null` for a tick record, and whether it is a save record, whose depth holds the
    /// entry index it saved.
    private @Nullable EventRegistry[] registries = new EventRegistry[INITIAL_RECORDS];
    private boolean[] saves = new boolean[INITIAL_RECORDS];

    /// Whether each dispatch record counts in its registry's attention: it blocked a module.
    private boolean[] flagged = new boolean[INITIAL_RECORDS];

    /// The version of the array of entries each save record holds.
    private int[] versions = new int[INITIAL_RECORDS];
    private long[] serials = new long[INITIAL_RECORDS];
    private boolean[] grantings = new boolean[INITIAL_RECORDS];
    private int[] kept = new int[INITIAL_RECORDS];
    private int[] omitted = new int[INITIAL_RECORDS];

    /// How many modules each record blocked.
    private int[] blockings = new int[INITIAL_RECORDS];

    /// Each record's table of trap counts by module index, valid where its stamp is the record's serial number;
    /// empty until the record's first trap.
    private int[][] trapCounts = new int[INITIAL_RECORDS][0];

    private long[][] trapStamps = new long[INITIAL_RECORDS][0];
    private int size;

    /// The serial number of the last dispatch that began.
    private long serial;

    /// The VM's registries, whose attention fields count the disabled modules.
    private EventRegistry[] allRegistries = new EventRegistry[0];

    /// Whether the next dispatch grants per-module shares (ED2).
    private boolean grant;

    /// The serial number of the running dispatch that grants shares, 0 for none.
    private long grantingSerial;

    /// The steps and bytes left in each module's share of the granting dispatch, by module index, valid where their
    /// stamp is its serial number.
    private long[] shareSteps = new long[INITIAL_RECORDS];

    private long[] shareBytes = new long[INITIAL_RECORDS];
    private long[] shareStamps = new long[INITIAL_RECORDS];

    /// The index of the module whose share the granting dispatch's running handler uses.
    private int shareKey;

    /// The share the granting dispatch set aside, which it resumes when it ends.
    private long outerSteps;

    private long outerBytes;
    private @Nullable String outerOwner;

    /// The name of each module, by index, which a share names as its grantee.
    private @Nullable String[] moduleNames = new String[INITIAL_RECORDS];

    /// Whether each module is disabled, by module index (milestone 8 design ED3, plan refinement 21): written only
    /// by [#setDisabled(int, boolean)], which the VM's `disableModule` and `enableModule` call; a fresh index
    /// starts enabled, and [ModuleIndex#NONE]'s flag is never set.
    private boolean[] disabled = new boolean[INITIAL_RECORDS];

    /// How many modules are disabled.
    private int disabledCount;

    /// Creates an empty stack of an unmetered, untimed VM.
    public DispatchStack() {
        this(null, null);
    }

    /// Creates an empty stack of a VM whose meter is `meter`, `null` if it is unmetered, and whose timer is `timer`,
    /// `null` if its engine is untimed.
    public DispatchStack(@Nullable Meter meter, @Nullable Timer timer) {
        this.meter = meter;
        this.vmTimer = timer;
        this.timer = timer;
    }

    /// Returns the VM's timer, `null` if its engine is untimed, whether its timing is on or off.
    public @Nullable Timer vmTimer() {
        return vmTimer;
    }

    /// Returns the VM's timer while its timing is on, `null` while it is off or if its engine is untimed.
    public @Nullable Timer timer() {
        return timer;
    }

    /// Turns the VM's timing on, or off if `on` is `false`, between calls; the VM's engine is timed.
    public void setTiming(boolean on) {
        var running = Objects.requireNonNull(vmTimer);
        running.setRunning(on);
        timer = on ? running : null;
    }

    /// Adds `registry`, a registry of the VM, whose attention field the disabled modules count in.
    public void addRegistry(EventRegistry registry) {
        allRegistries = Arrays.copyOf(allRegistries, allRegistries.length + 1);
        allRegistries[allRegistries.length - 1] = registry;
        registry.addAttention(disabledCount);
    }

    /// Pushes the record of a metered or timed dispatch of `registry` that begins inside `nesting` host entries,
    /// whose meter's depth is `depth`, 0 in an unmetered VM, and returns whether it grants per-module shares: the
    /// flag a host raise's entry set, which it clears. A granting dispatch sets the running share aside. In a timed
    /// VM, the dispatch begins on the timer, whose module its handlers switch.
    boolean push(EventRegistry registry, int depth, int nesting) {
        var granting = grant && meter != null;
        grant = false;
        pushRecord(registry, depth, nesting, false);
        grantings[size - 1] = granting;
        if (granting) {
            setOuterShareAside();
        }
        if (timer != null) {
            timerDepths[size - 1] = timer.beginDispatch();
        }
        return granting;
    }

    /// Makes sure the top record is the dispatch record of the running dispatch of `registry`, which an unmetered
    /// VM pushes at the dispatch's first trap only, the dispatch having begun inside `nesting` host entries.
    void ensureRecord(EventRegistry registry, int nesting) {
        if (!isRecordOf(registry)) {
            pushRecord(registry, 0, nesting, false);
        }
    }

    /// Pushes a save record of `registry`: a dispatch of it begins inside `nesting` host entries while another
    /// one, looping over the array of entries of version `version`, calls the handler of the entry of index
    /// `calling`, which the registry gets back when the new dispatch ends.
    void pushSave(EventRegistry registry, int calling, int version, int nesting) {
        pushRecord(registry, calling, nesting, true);
        versions[size - 1] = version;
    }

    /// Returns the version of the array of entries the top record, a save record, holds.
    int savedVersion() {
        return versions[size - 1];
    }

    /// Pushes the tick record of a tick of the VM's scheduler that begins inside `nesting` host entries, whose
    /// meter's depth is `depth`, 0 in an unmetered VM (milestone 10 design 7.1), as [#push] does a dispatch's
    /// record: the tick grants per-module shares, keyed by each coroutine's starting module, if its host entry set
    /// the flag, which it clears; in a timed VM, it begins a dispatch on the timer.
    void pushTick(int depth, int nesting) {
        var granting = grant && meter != null;
        grant = false;
        pushRecord(null, depth, nesting, false);
        grantings[size - 1] = granting;
        if (granting) {
            setOuterShareAside();
        }
        if (timer != null) {
            timerDepths[size - 1] = timer.beginDispatch();
        }
    }

    /// Returns whether the running tick, whose record is the top one, grants per-module shares.
    boolean grantingTick() {
        return grantings[size - 1];
    }

    /// Begins a resume of a coroutine started by the module of index `startingModule`, whose function is of the
    /// module of index `functionModule`, in the running tick, whose record is the top one (milestone 10 design
    /// 7.1): in a tick that grants shares, switches the meter to the starting module's share; in a timed VM, makes
    /// the function's module the timer's current one.
    void startCoroutine(int startingModule, int functionModule) {
        startHandler(startingModule, functionModule);
    }

    /// Pops the top record if it is a tick record: what the end of a tick does. A throwable leaving the tick
    /// leaves the records above it, which its host entry pops with it ([#unwindEntry]).
    void popTick() {
        if (size > 0 && registries[size - 1] == null) {
            pop();
        }
    }

    /// Returns whether the running tick, whose record is the top one, blocked the module of index `key`: the
    /// coroutines it started trapped as many times as a dispatch's allowance (milestone 10 design 7.1).
    boolean blocked(int key) {
        return blockings[size - 1] > 0 && countOf(key) == BLOCKED;
    }

    private void pushRecord(@Nullable EventRegistry registry, int depth, int nesting, boolean save) {
        if (size == depths.length) {
            grow();
        }
        serial++;
        registries[size] = registry;
        saves[size] = save;
        flagged[size] = false;
        depths[size] = depth;
        timerDepths[size] = NOT_TIMED;
        nestings[size] = nesting;
        serials[size] = serial;
        grantings[size] = false;
        kept[size] = 0;
        omitted[size] = 0;
        blockings[size] = 0;
        size++;
    }

    private void grow() {
        var length = size * 2;
        registries = Arrays.copyOf(registries, length);
        saves = Arrays.copyOf(saves, length);
        flagged = Arrays.copyOf(flagged, length);
        versions = Arrays.copyOf(versions, length);
        depths = Arrays.copyOf(depths, length);
        timerDepths = Arrays.copyOf(timerDepths, length);
        nestings = Arrays.copyOf(nestings, length);
        serials = Arrays.copyOf(serials, length);
        grantings = Arrays.copyOf(grantings, length);
        kept = Arrays.copyOf(kept, length);
        omitted = Arrays.copyOf(omitted, length);
        blockings = Arrays.copyOf(blockings, length);
        trapCounts = Arrays.copyOf(trapCounts, length);
        trapStamps = Arrays.copyOf(trapStamps, length);
        for (var record = size; record < length; record++) {
            trapCounts[record] = new int[0];
            trapStamps[record] = new long[0];
        }
    }

    private void setOuterShareAside() {
        var current = requireMeter();
        grantingSerial = serial;
        outerSteps = current.stepsLeft();
        outerBytes = current.bytesLeft();
        outerOwner = current.shareOwner();
        shareKey = ModuleIndex.NONE;
    }

    /// Counts the dispatch record `record` in its registry's attention, once; a tick record has no registry.
    private void flag(int record) {
        var registry = registries[record];
        if (!flagged[record] && registry != null) {
            flagged[record] = true;
            registry.addAttention(1);
        }
    }

    /// Returns whether the top record is a dispatch record of `registry`: the running dispatch's, if it has one.
    boolean isRecordOf(EventRegistry registry) {
        return size > 0 && !saves[size - 1] && registries[size - 1] == registry;
    }

    /// Returns whether the top record is a save record of `registry`.
    boolean isSaveOf(EventRegistry registry) {
        return size > 0 && saves[size - 1] && registries[size - 1] == registry;
    }

    /// Returns the module index of the share and allowance of `entry`, whose handler is `value` (design ED1): its
    /// function's module's, or its owner's when the function's slot is retired.
    static int keyOf(Subscription entry, FunctionValue value) {
        var index = value.slot().moduleIndex();
        return index != ModuleIndex.NONE ? index : entry.ownerIndex();
    }

    /// Returns whether the next dispatch grants per-module shares.
    boolean grantPending() {
        return grant;
    }

    /// Returns whether the running dispatch, of `registry`, grants per-module shares.
    boolean granting(EventRegistry registry) {
        return isRecordOf(registry) && grantings[size - 1];
    }

    /// Returns the module index of the share the granting dispatch's running handler uses.
    int shareKey() {
        return shareKey;
    }

    /// Returns the meter's depth the running dispatch recorded.
    int top() {
        return depths[size - 1];
    }

    /// Pops the top record, and returns the meter's depth it recorded, or the entry a save record saved; a
    /// granting dispatch resumes the share it set aside. A timed dispatch ends on the timer first, which charges
    /// the module of its last handler before the share changes, and reads the share again after.
    int pop() {
        size--;
        var registry = registries[size];
        registries[size] = null;
        if (flagged[size] && registry != null) {
            registry.addAttention(-1);
        }
        var timing = timer;
        if (timing != null && timerDepths[size] != NOT_TIMED) {
            timing.endDispatch(timerDepths[size]);
        }
        if (grantings[size]) {
            endGrant();
            if (timing != null) {
                timing.rebaseline();
            }
        }
        return depths[size];
    }

    private void endGrant() {
        grantingSerial = 0;
        requireMeter().resumeShare(outerSteps, outerBytes, outerOwner);
        outerOwner = null;
    }

    /// Returns how many records the stack holds.
    public int depth() {
        return size;
    }

    /// Sets whether the next dispatch grants per-module shares (ED2): what a host raise's entry does, and every
    /// metered entry clears as it ends.
    public void setGrant(boolean granted) {
        grant = granted;
    }

    /// Looks at `entry`, whose handler is `value`, which the running dispatch, of `registry`, is about to call:
    /// returns whether it is skipped, because its owner or its function's module is disabled (ED3), or because
    /// the dispatch blocked the module of its share (ED1, ED4); otherwise, in a dispatch that grants shares,
    /// switches the meter to that module's share, and in a timed VM makes that module the timer's current one
    /// (milestone 9 design 4.2). What [EventRegistry#activeValue] calls off its fast path.
    boolean attend(EventRegistry registry, Subscription entry, FunctionValue value) {
        if (disabledCount > 0
                && (isDisabled(entry.ownerIndex()) || isDisabled(value.slot().moduleIndex()))) {
            return true;
        }
        if (!isRecordOf(registry)) {
            return false;
        }
        var key = keyOf(entry, value);
        if (blockings[size - 1] > 0 && countOf(key) == BLOCKED) {
            return true;
        }
        startHandler(key, key);
        return false;
    }

    /// Begins a handler in the running dispatch, on the share of the module of index `shareKey` and timed as the
    /// module of index `timedModule`'s: in a dispatch that grants shares, switches the meter to that share; in a
    /// timed VM, makes the timed module the timer's current one, the timer charging the module it leaves before the
    /// share changes and reading the new share after. An event handler's two modules are the same; a coroutine's
    /// are its starting module and its function's (milestone 10 design 7.1).
    private void startHandler(int shareKey, int timedModule) {
        var timing = timer;
        if (timing != null) {
            timing.charge();
        }
        if (grantings[size - 1]) {
            switchShare(shareKey);
        }
        if (timing != null) {
            timing.startHandler(timedModule);
        }
    }

    /// Switches the meter to the share of the module of index `key` in the granting dispatch (ED1), keeping what is
    /// left of the share it leaves: a fresh share the first time the dispatch reaches one of the module's handlers,
    /// the one it left otherwise.
    private void switchShare(int key) {
        var current = requireMeter();
        if (shareKey != ModuleIndex.NONE) {
            shareSteps[shareKey] = current.stepsLeft();
            shareBytes[shareKey] = current.bytesLeft();
        }
        if (key >= shareStamps.length) {
            var length = Math.max(key + 1, shareStamps.length * 2);
            shareSteps = Arrays.copyOf(shareSteps, length);
            shareBytes = Arrays.copyOf(shareBytes, length);
            shareStamps = Arrays.copyOf(shareStamps, length);
        }
        var grantee = key < moduleNames.length ? moduleNames[key] : null;
        if (shareStamps[key] != grantingSerial) {
            shareStamps[key] = grantingSerial;
            current.startShare(grantee);
        } else {
            current.resumeShare(shareSteps[key], shareBytes[key], grantee);
        }
        shareKey = key;
    }

    /// Counts a handler trap toward the allowance of the module of index `key` in the running dispatch (ED4),
    /// blocking the module at its eighth.
    void countTrap(int key) {
        var count = countOf(key);
        if (key != ModuleIndex.NONE && count != BLOCKED) {
            setCount(key, count + 1 >= ALLOWANCE ? BLOCKED : count + 1);
        }
    }

    /// Blocks the module of index `key` in the running dispatch: its share is spent (ED1).
    void block(int key) {
        if (key != ModuleIndex.NONE && countOf(key) != BLOCKED) {
            setCount(key, BLOCKED);
        }
    }

    private int countOf(int key) {
        var top = size - 1;
        var stamps = trapStamps[top];
        return key < stamps.length && stamps[key] == serials[top] ? trapCounts[top][key] : 0;
    }

    private void setCount(int key, int count) {
        var top = size - 1;
        var stamps = trapStamps[top];
        var counts = trapCounts[top];
        if (key >= stamps.length) {
            var length = Math.max(key + 1, Math.max(INITIAL_RECORDS, stamps.length * 2));
            stamps = Arrays.copyOf(stamps, length);
            counts = Arrays.copyOf(counts, length);
            trapStamps[top] = stamps;
            trapCounts[top] = counts;
        }
        if (stamps[key] != serials[top]) {
            stamps[key] = serials[top];
            counts[key] = 0;
        }
        counts[key] = count;
        if (count == BLOCKED) {
            blockings[top]++;
            flag(top);
        }
    }

    /// Returns whether the running dispatch may keep one more trap as a suppressed exception of its first, and
    /// counts it kept if so, omitted otherwise (ED4).
    boolean keepTrap() {
        var top = size - 1;
        if (kept[top] < KEPT_TRAPS) {
            kept[top]++;
            return true;
        }
        omitted[top]++;
        return false;
    }

    /// Returns how many traps the running dispatch omitted.
    int omitted() {
        return omitted[size - 1];
    }

    /// Names the module of index `moduleIndex` `name`, which shares granted to it name (ED1), and under which a timed
    /// VM charges it.
    public void nameModule(int moduleIndex, String name) {
        if (moduleIndex >= moduleNames.length) {
            moduleNames = Arrays.copyOf(moduleNames, Math.max(moduleIndex + 1, moduleNames.length * 2));
        }
        moduleNames[moduleIndex] = name;
        if (vmTimer != null) {
            vmTimer.nameModule(moduleIndex, name);
        }
    }

    /// Marks the module of index `moduleIndex` disabled or enabled, `disable` saying which (milestone 8 design FI3).
    public void setDisabled(int moduleIndex, boolean disable) {
        if (moduleIndex >= disabled.length) {
            disabled = Arrays.copyOf(disabled, Math.max(moduleIndex + 1, disabled.length * 2));
        }
        if (disabled[moduleIndex] != disable) {
            disabled[moduleIndex] = disable;
            var change = disable ? 1 : -1;
            disabledCount += change;
            for (var registry : allRegistries) {
                registry.addAttention(change);
            }
        }
    }

    /// Returns whether the module of index `moduleIndex` is disabled.
    public boolean isDisabled(int moduleIndex) {
        return moduleIndex < disabled.length && disabled[moduleIndex];
    }

    /// Pops the records of the dispatches that began inside the host entry at `nesting`, the innermost running one,
    /// which a throwable leaves: a registry whose dispatch record it pops forgets the entry it noted, as a trap
    /// that leaves a metered dispatch outside a handler's call requires, and gets back the entry a save record
    /// saved. If the throwable may have crossed dispatches without their registries seeing it, `crossed` (any
    /// throwable but an ordinary trap), and the entry is the outermost, every registry forgets its dispatches,
    /// which may have kept no record. Inside an outer entry, which a host that catches the throwable keeps running,
    /// a registry may keep the index the crossed dispatch noted, and the arrays it replaces, until the outermost
    /// entry ends.
    public void unwindEntry(int nesting, boolean crossed) {
        while (size > 0 && nestings[size - 1] >= nesting) {
            var registry = registries[size - 1];
            var save = saves[size - 1];
            var version = versions[size - 1];
            var depth = pop();
            if (registry != null) {
                registry.resumeCalling(save ? depth : EventRegistry.NOT_CALLING, version);
            }
        }
        if (crossed && nesting == 1) {
            for (var registry : allRegistries) {
                registry.forgetDispatches();
            }
        }
    }

    /// Returns whether every registry is between dispatches and the stack is empty; for the invariants.
    public boolean isIdle() {
        if (size != 0) {
            return false;
        }
        for (var registry : allRegistries) {
            if (!registry.isIdle()) {
                return false;
            }
        }
        return true;
    }

    private Meter requireMeter() {
        var current = meter;
        if (current == null) {
            throw new IllegalStateException("shares need a meter");
        }
        return current;
    }
}
