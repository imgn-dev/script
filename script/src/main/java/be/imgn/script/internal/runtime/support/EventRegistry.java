package be.imgn.script.internal.runtime.support;

import static java.util.Objects.requireNonNull;

import be.imgn.script.ScriptTrap;
import be.imgn.script.TrapKind;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.runtime.VmEvents;
import java.util.ArrayList;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// The registry of one event in one VM (milestone 6 design 9.6), created with the VM: an array of entries in
/// dispatch order, replaced, never changed, when an installation registers its handlers, when a script
/// subscribes or cancels a handler, and when an installation fails (copy-on-write), so that a dispatch reads it
/// once and loops over a snapshot that nothing changes under it: a handler subscribed during a dispatch first
/// runs for the next raise, and one cancelled is skipped, its entry's value cleared. The active entries hold
/// counted references to their handlers, so they are roots of the recount (design 9.6).
///
/// The engine's event bridge unit dispatches through the members generated code may call (design 9.5): for each
/// entry of [#snapshot()] that [#activeValue(Subscription[], int)] gives a value of, [#enter(FunctionValue)], the
/// call, [#trapped(ScriptTrap, int, ScriptTrap)] if it throws a trap, and [#leave(int)]; then
/// [#finish(ScriptTrap)]. Raising allocates nothing. In an unmetered, untimed VM, a dispatch in which no handler
/// traps and no module is disabled reads each entry's live value and notes its index, one `int`, and nothing else:
/// its record on the VM's [DispatchStack] is pushed at its first trap. A metered or timed dispatch, a **recording**
/// one, has one from [#snapshot()] to [#finish(ScriptTrap)] (milestone 8 design ED2, milestone 9 design 4.3), holding
/// the meter's depth after the dispatch's own units, to which a handler's trap restores it (ED7), and the timer's
/// depth, which its end restores. The methods that may let a trap out of the dispatch, where an outer
/// dispatcher can catch it, pop it first; any other throwable leaves through a host entry, which unwinds the stack.
///
/// Used on the VM's thread only.
public final class EventRegistry {

    /// The index of no entry: [#calling] between dispatches.
    static final int NOT_CALLING = -1;

    private final String path;
    private final PinStack pinStack;
    private final DispatchStack dispatches;

    /// The VM's meter, `null` in an unmetered VM (milestone 8 design MT1).
    private final @Nullable Meter meter;

    /// Whether the VM is metered or timed, so that every dispatch keeps a record (milestone 9 design 4.3); set once,
    /// so that an unmetered, untimed dispatch pays the test of one final field for it.
    private final boolean recording;

    private final VmEvents events;

    /// The active subscriptions each module of the VM owns (milestone 8 design AL7).
    private final SubscriptionCounts counts;
    private Subscription[] entries;

    /// The number of subscriptions made so far, which orders them.
    private long subscriptions;

    /// What keeps the entries' handlers off the fast path of [#activeValue] in an unmetered, untimed VM: the VM's
    /// disabled modules and this registry's running dispatch records that blocked a module, which [DispatchStack]
    /// counts.
    private int attention;

    /// The index, in its snapshot, of the entry whose handler the running dispatch of this registry called last,
    /// [#NOT_CALLING] between dispatches: the one `int` a dispatch notes per handler, which a trap reads, since the
    /// bridge tells the trap path neither the entry nor its value.
    private int calling = NOT_CALLING;

    /// The number of arrays of entries published so far, which tells the array a dispatch loops over.
    private int version;

    /// The version of the array the running dispatch of this registry loops over.
    private int dispatchVersion;

    /// The arrays of entries the running dispatches loop over that were replaced while they ran, by version;
    /// `null` for none.
    private @Nullable ArrayList<Former> formers;

    /// The entries removed while a dispatch of this registry ran, with the values they held, which a trap may
    /// still name; `null` for none.
    private @Nullable ArrayList<Called> detached;

    /// Creates the empty registry of the event `path` of a VM whose pin stack is `pinStack`, whose dispatch stack
    /// is `dispatches`, whose meter is `meter`, `null` if it is unmetered, whose trap policy `events` applies, and
    /// whose modules' subscriptions `counts` counts.
    public EventRegistry(
            String path,
            PinStack pinStack,
            DispatchStack dispatches,
            @Nullable Meter meter,
            VmEvents events,
            SubscriptionCounts counts) {
        this.counts = counts;
        this.path = path;
        this.pinStack = pinStack;
        this.dispatches = dispatches;
        this.meter = meter;
        this.recording = meter != null || dispatches.vmTimer() != null;
        this.events = events;
        this.entries = new Subscription[0];
    }

    /// Returns the VM's meter, `null` in an unmetered VM.
    @Nullable
    Meter meter() {
        return meter;
    }

    /// Returns the active subscriptions each module of the VM owns.
    SubscriptionCounts counts() {
        return counts;
    }

    /// Returns the VM's dispatch stack.
    DispatchStack dispatches() {
        return dispatches;
    }

    /// Returns the event's path.
    public String path() {
        return path;
    }

    /// Returns the current entries, in dispatch order, which are never changed.
    public Subscription[] entries() {
        return entries;
    }

    /// Begins a dispatch, and returns the entries it loops over ([#entries()]): in a metered VM, charges the scan of
    /// a dispatch that grants no shares (ED8) and adds the dispatch's units to the depth (design CD2); then, in a
    /// metered or timed VM, pushes the dispatch's record, holding the depth after them (ED2), so that a depth trap
    /// leaves no record. A dispatch
    /// that begins while another of this registry calls a handler saves the entry that one calls.
    ///
    /// @throws ScriptTrap `call depth exceeded`, if the dispatch would pass the call depth
    public Subscription[] snapshot() {
        var current = meter;
        var snapshot = entries;
        if (current != null) {
            if (!dispatches.grantPending()) {
                current.chargeWork(snapshot.length);
            }
            current.enter(0, Meter.DISPATCH_DEPTH);
        }
        if (calling != NOT_CALLING) {
            dispatches.pushSave(this, calling, dispatchVersion, events.hostNesting());
            calling = NOT_CALLING;
        }
        dispatchVersion = version;
        if (recording) {
            dispatches.push(this, current != null ? current.depth() : 0, events.hostNesting());
        }
        return snapshot;
    }

    /// Returns how many entries `snapshot` has.
    public static int size(Subscription[] snapshot) {
        return snapshot.length;
    }

    /// Returns the function value of entry `index` of `snapshot` if it is active and enabled, `null` if it was
    /// cancelled, if its owner or the module of its function is disabled (milestone 8 design ED3), or if
    /// the running dispatch blocked the module of its share (ED1, ED4), so that a module disabled before or
    /// during the dispatch loses its handlers from that moment; notes the entry as the one the dispatch calls.
    /// The entry's live value answers at once: it is its value while the VM is neither metered nor timed and
    /// nothing needs attention ([#isFast()]), `null` otherwise, when [#attended(Subscription, int)] looks further.
    public static @Nullable FunctionValue activeValue(Subscription[] snapshot, int index) {
        var entry = snapshot[index];
        var live = entry.liveValue();
        if (live == null) {
            return attended(entry, index);
        }
        entry.registry().calling = index;
        return live;
    }

    /// Returns the value of `entry` if its handler is to be called, `null` if not, as [#activeValue] does when the
    /// entry's live value is `null`: in a dispatch that grants shares, switches the meter to the share of the
    /// handler's module (ED1). Notes `index`, the entry's in the snapshot, as the one the dispatch calls.
    private static @Nullable FunctionValue attended(Subscription entry, int index) {
        var value = entry.value();
        if (value == null) {
            return null;
        }
        var registry = entry.registry();
        if (registry.dispatches.attend(registry, entry, value)) {
            return null;
        }
        registry.calling = index;
        return value;
    }

    /// Begins the call of a handler whose value is `value` (design 9.5 step 2): returns the depth of the pin
    /// stack, to which the call unwinds, then protects the value (F9), which an immortal value needs nothing
    /// for.
    public int enter(FunctionValue value) {
        var depth = pinStack.depth();
        pinStack.protect(value);
        return depth;
    }

    /// Handles `trap`, which the call of a handler that began at the pin stack's depth `depth` threw (design
    /// 9.5 step 4): applies the VM's trap policy once the handler's frames are unwound, and returns the first
    /// trap of the dispatch, to be thrown when every handler ran, if there is no listener; `first` is the first
    /// trap so far, `null` if none. In a metered VM, first restores the meter's depth the dispatch recorded
    /// (milestone 8 design ED7), so that the next handler starts where this one did. A throwable the policy
    /// lets out (the listener's, or a script raise's budget trap, ED5) ends the dispatch.
    public @Nullable ScriptTrap trapped(ScriptTrap trap, int depth, @Nullable ScriptTrap first) {
        var current = meter;
        if (current != null) {
            current.restoreDepth(dispatches.top());
        }
        var ended = true;
        try {
            var kept = handle(trap, depth, first);
            ended = false;
            return kept;
        } finally {
            if (ended) {
                endDispatch();
            }
        }
    }

    /// Applies the trap policy to `trap` (milestone 8 design ED1, ED4, ED5, FI1): unwinds what the handler left,
    /// counts the trap as a fault, against the subscriber if the handler's slot is retired, and notes a budget or
    /// VM-size trap's fault as the module's whose allowance the handler counts toward; treats the budget trap
    /// of a spent share as the end of the module's handlers in a raise that grants shares, and rethrows it from any
    /// other dispatch; charges a trap no dispatch of the VM reported before and counts it toward the allowance of
    /// the module whose share the handler ran on; then reports it.
    private @Nullable ScriptTrap handle(ScriptTrap trap, int depth, @Nullable ScriptTrap first) {
        events.abandon(trap, depth);
        var current = meter;
        if (current == null) {
            dispatches.ensureRecord(this, events.hostNesting());
        }
        var called = callingEntry();
        var entry = called == null ? null : called.entry();
        var value = called == null ? null : called.value();
        var granting = dispatches.granting(this);
        var key = granting ? dispatches.shareKey() : keyOf(entry, value);
        var subscriber = subscriberOf(entry, value);
        var access = ApiAccess.factory();
        if (value != null) {
            access.noteEntryPoint(trap, value.slot().identity().scriptFunction());
        }
        noteFaultModule(trap, key);
        if (current != null && isBudgetTrap(trap) && current.exhausted()) {
            if (!granting) {
                throw withEarlierTraps(trap, first, null);
            }
            dispatches.block(key);
            events.countFault(trap, subscriber);
            access.markReported(trap, dispatches);
            noteSubscriber(trap, entry);
        } else {
            events.countFault(trap, subscriber);
            if (access.markReported(trap, dispatches)) {
                noteSubscriber(trap, entry);
                if (current != null) {
                    charge(current, trap, first, key, granting);
                }
                dispatches.countTrap(key);
            }
        }
        return report(trap, first);
    }

    /// Returns the module index of the allowance of the handler of `entry`, whose value is `value` (ED1): its
    /// function's module's, or its owner's when the function's slot is retired or the value is not known;
    /// [ModuleIndex#NONE] if the entry is not known.
    private static int keyOf(@Nullable Subscription entry, @Nullable FunctionValue value) {
        if (entry == null) {
            return ModuleIndex.NONE;
        }
        return value == null ? entry.ownerIndex() : DispatchStack.keyOf(entry, value);
    }

    /// Returns the module index a trap of the handler of `entry`, whose value is `value`, counts against instead of
    /// the module it names (FI1): the owner's, if the function's slot is retired, [ModuleIndex#NONE] otherwise.
    private static int subscriberOf(@Nullable Subscription entry, @Nullable FunctionValue value) {
        return entry != null && value != null && value.slot().moduleIndex() == ModuleIndex.NONE
                ? entry.ownerIndex()
                : ModuleIndex.NONE;
    }

    /// Notes the module of index `key`, the handler's allowance's, as the one `trap` counts against if it is a
    /// budget or VM-size trap (FI1): a script raise's handler spends its raiser's share (ED5), so the module of
    /// the handler, which spent it, is at fault rather than the budget's owner.
    private static void noteFaultModule(ScriptTrap trap, int key) {
        if (isBudgetTrap(trap) || trap.kind() == TrapKind.VM_SIZE_EXCEEDED) {
            ApiAccess.factory().noteFaultModule(trap, key);
        }
    }

    /// Names the owner of `entry`, if it is known, as the subscriber of the handler that threw `trap` (TR5).
    private static void noteSubscriber(ScriptTrap trap, @Nullable Subscription entry) {
        if (entry != null) {
            ApiAccess.factory().noteSubscriber(trap, entry.owner());
        }
    }

    /// Returns whether `trap` is a budget trap, of the execution or the allocation budget.
    private static boolean isBudgetTrap(ScriptTrap trap) {
        return trap.kind() == TrapKind.EXECUTION_BUDGET_EXCEEDED || trap.kind() == TrapKind.ALLOCATION_BUDGET_EXCEEDED;
    }

    /// Charges `trap`, a handler's, against the share the handler ran on, `meter`'s running one (ED4): a raise that
    /// grants shares blocks the module of index `key` if that spends its share; any other dispatch rethrows the
    /// budget trap of the spent share at once, with `first`, the dispatch's first trap so far, and `trap`
    /// suppressed (ED5).
    private void charge(Meter meter, ScriptTrap trap, @Nullable ScriptTrap first, int key, boolean granting) {
        if (granting) {
            if (meter.chargeTrapQuietly()) {
                dispatches.block(key);
            }
            return;
        }
        try {
            meter.chargeTrap();
        } catch (ScriptTrap exhausted) {
            ApiAccess.factory().noteFaultModule(exhausted, key);
            throw withEarlierTraps(exhausted, first, trap);
        }
    }

    /// Returns `budget`, a budget trap leaving the dispatch, with `first`, the dispatch's first trap so far, and
    /// `other`, when they are not `null` and differ from it, added as suppressed exceptions (ED5): no trap is
    /// silent. The traps the dispatch omitted are added to `first`'s.
    private ScriptTrap withEarlierTraps(ScriptTrap budget, @Nullable ScriptTrap first, @Nullable ScriptTrap other) {
        if (first != null && first != budget) {
            var omitted = dispatches.omitted();
            if (omitted > 0) {
                ApiAccess.factory().addOmittedTraps(first, omitted);
            }
            budget.addSuppressed(first);
        }
        if (other != null && other != budget && other != first) {
            budget.addSuppressed(other);
        }
        return budget;
    }

    /// Reports `trap` to the host's listener, and returns `first`; without a listener, returns the dispatch's first
    /// trap, `first` or `trap`, with `trap` kept as a suppressed exception of `first` while the dispatch keeps
    /// fewer than 63, omitted otherwise (ED4).
    private @Nullable ScriptTrap report(ScriptTrap trap, @Nullable ScriptTrap first) {
        if (events.reportToListener(path, trap)) {
            return first;
        }
        if (first == null) {
            return trap;
        }
        if (trap != first && dispatches.keepTrap()) {
            first.addSuppressed(trap);
        }
        return first;
    }

    /// Ends the call of a handler that began at the pin stack's depth `depth` (design 9.5 step 5): unwinds to
    /// it, which undoes the protection after a return, and nothing after a trap, which unwound already.
    public void leave(int depth) {
        pinStack.unwindTo(depth);
    }

    /// Ends a dispatch: in a metered VM, pops its record and gives its units back (milestone 8 design ED2),
    /// then throws `first`, the first trap of a handler when there is no listener, with the later ones
    /// suppressed; throws nothing if no handler trapped.
    public void finish(@Nullable ScriptTrap first) {
        var current = meter;
        if (current == null && dispatches.depth() == 0) {
            calling = NOT_CALLING;
            if (detached != null || formers != null) {
                forgetReplaced();
            }
            if (first != null) {
                throw first;
            }
            return;
        }
        var omitted = 0;
        if (dispatches.isRecordOf(this)) {
            omitted = dispatches.omitted();
            var depth = dispatches.pop();
            if (current != null) {
                current.restoreDepth(depth - Meter.DISPATCH_DEPTH);
            }
        }
        endCalling();
        if (first != null) {
            if (omitted > 0) {
                ApiAccess.factory().addOmittedTraps(first, omitted);
            }
            throw first;
        }
    }

    /// Ends the running dispatch of this registry, which a throwable leaves: pops its record, if it has one, and
    /// gives the registry back the entry an outer dispatch of it was calling.
    private void endDispatch() {
        if (dispatches.isRecordOf(this)) {
            dispatches.pop();
        }
        endCalling();
    }

    /// Gives the registry back the entry the dispatch of it that the ending one ran inside was calling, which a save
    /// record holds, or none.
    private void endCalling() {
        if (dispatches.isSaveOf(this)) {
            var savedVersion = dispatches.savedVersion();
            resumeCalling(dispatches.pop(), savedVersion);
        } else {
            resumeCalling(NOT_CALLING, version);
        }
    }

    /// Notes `index` as the index of the entry the running dispatch of this registry calls, [#NOT_CALLING] for
    /// none, which also forgets the arrays and entries replaced during the dispatches, and `snapshotVersion` as the
    /// version of the array it loops over.
    void resumeCalling(int index, int snapshotVersion) {
        calling = index;
        dispatchVersion = snapshotVersion;
        if (index == NOT_CALLING) {
            forgetReplaced();
        }
    }

    /// Forgets the dispatches of this registry, none of which runs any longer: what the end of the outermost host
    /// entry does once a throwable crossed dispatches unseen.
    void forgetDispatches() {
        calling = NOT_CALLING;
        forgetReplaced();
    }

    private void forgetReplaced() {
        detached = null;
        formers = null;
    }

    /// Returns whether this registry's entries take the fast path of [#activeValue]: the VM is neither metered nor
    /// timed, and nothing needs attention.
    boolean isFast() {
        return !recording && attention == 0;
    }

    /// Adds `change` to the registry's attention field (ED3, ED4), which sets the entries' live values when it turns
    /// the fast path on or off; for the dispatch stack.
    void addAttention(int change) {
        var wasFast = isFast();
        attention += change;
        var fast = isFast();
        if (wasFast != fast) {
            for (var entry : entries) {
                entry.refresh(fast);
            }
        }
    }

    /// Lists `next` as the entries, each with its live value set. The array it replaces is kept while the running
    /// dispatch loops over it, for a trap to find the entry it called.
    private void publish(Subscription[] next) {
        if (calling != NOT_CALLING && dispatchVersion == version) {
            var replaced = formers;
            if (replaced == null) {
                replaced = new ArrayList<>();
                formers = replaced;
            }
            replaced.add(new Former(version, entries));
        }
        version++;
        entries = next;
        var fast = isFast();
        for (var entry : next) {
            entry.refresh(fast);
        }
    }

    /// Returns whether no dispatch of this registry runs; for the invariants.
    boolean isIdle() {
        return calling == NOT_CALLING && detached == null && formers == null;
    }

    /// Returns the entry whose handler the running dispatch of this registry called last, with the value it held
    /// then, `null` if no dispatch notes one: the trap path's search, by its index, in the array the dispatch loops
    /// over, the value among those of the entries removed since the dispatch began if the entry no longer holds it.
    private @Nullable Called callingEntry() {
        var index = calling;
        var snapshot = dispatchVersion == version ? entries : former(dispatchVersion);
        if (index == NOT_CALLING || snapshot == null || index >= snapshot.length) {
            return null;
        }
        var entry = snapshot[index];
        var value = entry.value();
        var removed = detached;
        if (value == null && removed != null) {
            for (var called : removed) {
                if (called.entry() == entry) {
                    return called;
                }
            }
        }
        return new Called(entry, value);
    }

    /// Returns the array of entries of version `wanted` that a running dispatch loops over, `null` if none was kept.
    private Subscription @Nullable [] former(int wanted) {
        var replaced = formers;
        if (replaced != null) {
            for (var kept : replaced) {
                if (kept.version == wanted) {
                    return kept.entries;
                }
            }
        }
        return null;
    }

    /// Registers the declared handler `value`, an installation constant, owned by the module `owner` in its
    /// installation `installation`, at position `sequence` among the installation's declared handlers (design
    /// 9.2): after every entry that precedes it. The array is replaced, so a dispatch running holds the snapshot
    /// it began with.
    public void register(FunctionValue value, String owner, int ownerIndex, long installation, int sequence) {
        RuntimeHooks.reach(RuntimeHooks.ALLOCATION);
        var entry = new Subscription(this, value, owner, ownerIndex, installation, false, sequence);
        publish(withEntry(entry));
    }

    /// Returns a new active subscription of this registry, holding `handler`, owned by the module `owner` in its
    /// installation `installation`, at position `sequence` among that installation's subscriptions, which the
    /// registry does not list yet: a subscription a load builds before the VM changes (milestone 7 design 10.1),
    /// listed once the restore attaches it. The handler is held as it is, the recount setting its holders. For the
    /// runtime.
    public Subscription loadedSubscription(
            FunctionValue handler, String owner, int ownerIndex, long installation, long sequence) {
        return new Subscription(this, handler, owner, ownerIndex, installation, true, sequence);
    }

    /// Lists `entry`, a subscription [#loadedSubscription] made, at its place in dispatch order: what a restore
    /// does once the owner's new variables are initialised (milestone 7 design 10.1 phase 3). Its handler is held
    /// as it is. For the runtime.
    public void attach(Subscription entry) {
        publish(withEntry(entry));
    }

    /// Lists the first `count` entries of `added`, subscriptions [#loadedSubscription] made, each at its place in
    /// dispatch order, as [#attach(Subscription)] does one by one, in time linear in the entries (a save may hold
    /// many): they are sorted, then merged into one new array. Their handlers are held as they are. For the
    /// runtime.
    public void attachAll(Subscription[] added, int count) {
        var sorted = sortedPrefix(added, count);
        var merged = new Subscription[entries.length + count];
        var kept = 0;
        var taken = 0;
        for (var index = 0; index < merged.length; index++) {
            var takeAdded = taken < count && (kept == entries.length || sorted[taken].precedes(entries[kept]));
            merged[index] = takeAdded ? sorted[taken++] : entries[kept++];
        }
        publish(merged);
    }

    /// Returns the first `count` entries of `added` in dispatch order, equal ones in the order given: a merge sort,
    /// so that a save's entries in any order cost `n log n`.
    private static Subscription[] sortedPrefix(Subscription[] added, int count) {
        var from = new Subscription[count];
        System.arraycopy(added, 0, from, 0, count);
        var to = new Subscription[count];
        for (var width = 1; width < count; width *= 2) {
            for (var start = 0; start < count; start += 2 * width) {
                mergeRuns(from, to, start, Math.min(start + width, count), Math.min(start + 2 * width, count));
            }
            var swap = from;
            from = to;
            to = swap;
        }
        return from;
    }

    private static void mergeRuns(Subscription[] from, Subscription[] to, int start, int middle, int end) {
        var left = start;
        var right = middle;
        for (var index = start; index < end; index++) {
            var takeRight = right < end && (left == middle || from[right].precedes(from[left]));
            to[index] = takeRight ? from[right++] : from[left++];
        }
    }

    /// Makes the subscriptions made from now on come after `entry`, a subscription a restore attaches (milestone
    /// 7 design 10.2). For the runtime.
    public void continueAfter(Subscription entry) {
        subscriptions = Math.max(subscriptions, entry.sequence() + 1);
    }

    /// Subscribes `handler`, borrowed, for the module `owner` in its installation `installation` (design 9.3, F9):
    /// the new entry comes after the installation's declared handlers and earlier subscriptions. In a metered VM,
    /// the copy of the array is charged, `entries / 16` steps (milestone 8 design 4.3), and the bytes of the
    /// subscription and the new array (AL2); the subscription's bytes, and the handler's deep size if it is a
    /// frozen copy, are added to the VM's size first (VS2). The entry and the new array are allocated next, then
    /// the handler is retained (R1, a heap copy of a scoped value), then the array is published (R8), so that the
    /// subscription is active from the return, for the next raise, and a dispatch running keeps its snapshot. A
    /// trap of the charges, of the subscription or of the handler's copy, leaves everything as it was.
    Subscription subscribe(FunctionValue handler, String owner, int ownerIndex, long installation) {
        counts.checkCap(ownerIndex);
        var meter = this.meter;
        if (meter != null) {
            meter.chargeWork(entries.length);
            meter.allocate(Meter.subscriptionAllocation(entries.length));
            meter.grow(Meter.SUBSCRIPTION_BYTES + Meter.referenceBytes(handler));
        }
        RuntimeHooks.reach(RuntimeHooks.ALLOCATION);
        var entry = new Subscription(this, handler, owner, ownerIndex, installation, true, subscriptions);
        var added = withEntry(entry);
        entry.hold(retainHandler(handler, meter));
        subscriptions++;
        publish(added);
        counts.activated(ownerIndex);
        return entry;
    }

    /// Returns `handler` retained for a new subscription, whose bytes were added to the size of the VM metered by
    /// `meter`, `null` if it is unmetered: a heap copy of a scoped handler may trap with `vm size exceeded`, which
    /// takes them back.
    private static FunctionValue retainHandler(FunctionValue handler, @Nullable Meter meter) {
        try {
            return requireNonNull(FunctionValue.retain(handler));
        } catch (ScriptTrap trap) {
            if (meter != null) {
                meter.shrink(Meter.SUBSCRIPTION_BYTES + Meter.referenceBytes(handler));
            }
            throw trap;
        }
    }

    /// Replaces the array by one without `entry`, which [Subscription#cancel()] cancels; does nothing if the
    /// array does not hold it.
    void remove(Subscription entry) {
        var position = indexOf(entry);
        if (position < 0) {
            return;
        }
        RuntimeHooks.reach(RuntimeHooks.ALLOCATION);
        var remaining = new Subscription[entries.length - 1];
        System.arraycopy(entries, 0, remaining, 0, position);
        System.arraycopy(entries, position + 1, remaining, position, remaining.length - position);
        publish(remaining);
        if (calling != NOT_CALLING) {
            var removed = detached;
            if (removed == null) {
                removed = new ArrayList<>();
                detached = removed;
            }
            removed.add(new Called(entry, entry.value()));
        }
    }

    /// Cancels every entry that the installation `installation`, which failed, owns, and every entry whose
    /// handler's slot is in `slots`, those of that installation, whoever owns it (design 2.5 rule 3): no dispatch,
    /// running or to come, calls them. The array is replaced first, then each entry is withdrawn, its handler
    /// released if `release`.
    public void cancelInstallation(long installation, Set<FunctionSlot> slots, boolean release) {
        var kept = new ArrayList<Subscription>();
        var withdrawn = new ArrayList<Subscription>();
        for (var entry : entries) {
            var value = entry.value();
            var failed = entry.installation() == installation || (value != null && slots.contains(value.slot()));
            if (failed) {
                withdrawn.add(entry);
            } else {
                kept.add(entry);
            }
        }
        if (withdrawn.isEmpty()) {
            return;
        }
        publish(kept.toArray(new Subscription[0]));
        for (var entry : withdrawn) {
            entry.withdraw(release);
        }
    }

    /// Removes the declared handlers of the installation `installation`, whose module a reload replaces (milestone 7
    /// design 11.2): the new code's are registered once its new variables are initialised. Their values are
    /// installation constants, so nothing is released. For the runtime.
    public void removeDeclaredHandlers(long installation) {
        var kept = new ArrayList<Subscription>();
        for (var entry : entries) {
            if (entry.isSubscribed() || entry.installation() != installation) {
                kept.add(entry);
            }
        }
        if (kept.size() != entries.length) {
            publish(kept.toArray(new Subscription[0]));
        }
    }

    /// Returns the number of subscriptions made so far, which a reload's journal records (milestone 7 design
    /// 11.5). For the runtime.
    public long subscriptionCount() {
        return subscriptions;
    }

    /// Withdraws every subscription the registry lists that was made since it had made `formerCount`
    /// subscriptions, each with a sequence number at least that, releasing its handler if `release`: what the
    /// rollback of a transaction does before it puts the recorded array back (milestone 8 design TX4), so that a
    /// handle to such a subscription, which a frozen callback may keep, cancels nothing later. The array is left
    /// as it is: the caller replaces it. For the runtime.
    public void withdrawSince(long formerCount, boolean release) {
        for (var entry : entries) {
            if (entry.isSubscribed() && entry.sequence() >= formerCount) {
                entry.withdraw(release);
            }
        }
    }

    /// Puts back `formerEntries`, the array of entries a reload's journal recorded, without those cancelled
    /// since, and `formerCount`, the number of subscriptions made then: the rollback of the reload (milestone 7
    /// design 11.5). The entries made since are dropped; the caller cancels the subscriptions among them. For
    /// the runtime.
    public void reinstate(Subscription[] formerEntries, long formerCount) {
        withdrawSince(formerCount, false);
        var active = new ArrayList<Subscription>();
        for (var entry : formerEntries) {
            if (!entry.isCancelled()) {
                active.add(entry);
            }
        }
        publish(active.size() == formerEntries.length ? formerEntries : active.toArray(new Subscription[0]));
        subscriptions = formerCount;
    }

    /// Returns a copy of the array with `entry` at its place in dispatch order: after every entry that precedes
    /// it.
    private Subscription[] withEntry(Subscription entry) {
        var position = entries.length;
        while (position > 0 && entry.precedes(entries[position - 1])) {
            position--;
        }
        var added = new Subscription[entries.length + 1];
        System.arraycopy(entries, 0, added, 0, position);
        added[position] = entry;
        System.arraycopy(entries, position, added, position + 1, entries.length - position);
        return added;
    }

    private int indexOf(Subscription entry) {
        for (var index = 0; index < entries.length; index++) {
            if (entries[index] == entry) {
                return index;
            }
        }
        return -1;
    }

    /// An entry a dispatch called, with the value it held when the dispatch called it.
    private record Called(Subscription entry, @Nullable FunctionValue value) {}

    /// An array of entries that was replaced while a dispatch looped over it, and its version.
    private static final class Former {

        private final int version;
        private final Subscription[] entries;

        Former(int version, Subscription[] entries) {
            this.version = version;
            this.entries = entries;
        }
    }
}
