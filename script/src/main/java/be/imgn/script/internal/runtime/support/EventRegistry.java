package be.imgn.script.internal.runtime.support;

import static java.util.Objects.requireNonNull;

import be.imgn.script.ScriptTrap;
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
/// entry of [#snapshot()] that [#activeValue(Subscription[], int)] gives a value of, [#enter(FunctionValue)],
/// the call, [#trapped(ScriptTrap, int, ScriptTrap)] if it throws a trap, and [#leave(int)]; then
/// [#finish(ScriptTrap)]. Raising allocates nothing.
///
/// Used on the VM's thread only.
public final class EventRegistry {

    private final String path;
    private final PinStack pinStack;
    private final VmEvents events;
    private Subscription[] entries;

    /// The number of subscriptions made so far, which orders them.
    private long subscriptions;

    /// Creates the empty registry of the event `path` of a VM whose pin stack is `pinStack` and whose trap
    /// policy `events` applies.
    public EventRegistry(String path, PinStack pinStack, VmEvents events) {
        this.path = path;
        this.pinStack = pinStack;
        this.events = events;
        this.entries = new Subscription[0];
    }

    /// Returns the event's path.
    public String path() {
        return path;
    }

    /// Returns the current entries, in dispatch order: the snapshot a dispatch loops over, which is never
    /// changed.
    public Subscription[] snapshot() {
        return entries;
    }

    /// Returns how many entries `snapshot` has.
    public static int size(Subscription[] snapshot) {
        return snapshot.length;
    }

    /// Returns the function value of entry `index` of `snapshot` if it is active, `null` if it was cancelled.
    public static @Nullable FunctionValue activeValue(Subscription[] snapshot, int index) {
        return snapshot[index].value();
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
    /// trap so far, `null` if none.
    public @Nullable ScriptTrap trapped(ScriptTrap trap, int depth, @Nullable ScriptTrap first) {
        return events.trapped(path, trap, depth, first);
    }

    /// Ends the call of a handler that began at the pin stack's depth `depth` (design 9.5 step 5): unwinds to
    /// it, which undoes the protection after a return, and nothing after a trap, which unwound already.
    public void leave(int depth) {
        pinStack.unwindTo(depth);
    }

    /// Ends a dispatch: throws `first`, the first trap of a handler when there is no listener, with the later
    /// ones suppressed; does nothing if no handler trapped.
    public static void finish(@Nullable ScriptTrap first) {
        if (first != null) {
            throw first;
        }
    }

    /// Registers the declared handler `value`, an installation constant, owned by the module `owner` in its
    /// installation `installation`, at position `sequence` among the installation's declared handlers (design
    /// 9.2): after every entry that precedes it. The array is replaced, so a dispatch running holds the snapshot
    /// it began with.
    public void register(FunctionValue value, String owner, long installation, int sequence) {
        RuntimeHooks.reach(RuntimeHooks.ALLOCATION);
        var entry = new Subscription(this, value, owner, installation, false, sequence);
        entries = withEntry(entry);
    }

    /// Returns a new active subscription of this registry, holding `handler`, owned by the module `owner` in its
    /// installation `installation`, at position `sequence` among that installation's subscriptions, which the
    /// registry does not list yet: a subscription a load builds before the VM changes (milestone 7 design 10.1),
    /// listed once the restore attaches it. The handler is held as it is, the recount setting its holders. For the
    /// runtime.
    public Subscription loadedSubscription(FunctionValue handler, String owner, long installation, long sequence) {
        return new Subscription(this, handler, owner, installation, true, sequence);
    }

    /// Lists `entry`, a subscription [#loadedSubscription] made, at its place in dispatch order: what a restore
    /// does once the owner's new variables are initialised (milestone 7 design 10.1 phase 3). Its handler is held
    /// as it is. For the runtime.
    public void attach(Subscription entry) {
        entries = withEntry(entry);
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
        entries = merged;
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

    /// Subscribes `handler`, borrowed, for the module `owner` in its installation `installation` (design 9.3,
    /// F9): the new entry comes after the installation's declared handlers and earlier subscriptions. The entry
    /// and the new array are allocated first, then the handler is retained (R1, a heap copy of a scoped value),
    /// then the array is published (R8), so that the subscription is active from the return, for the next
    /// raise, and a dispatch running keeps its snapshot.
    Subscription subscribe(FunctionValue handler, String owner, long installation) {
        RuntimeHooks.reach(RuntimeHooks.ALLOCATION);
        var entry = new Subscription(this, handler, owner, installation, true, subscriptions);
        var added = withEntry(entry);
        entry.hold(requireNonNull(FunctionValue.retain(handler)));
        subscriptions++;
        entries = added;
        return entry;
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
        entries = remaining;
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
        entries = kept.toArray(new Subscription[0]);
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
            entries = kept.toArray(new Subscription[0]);
        }
    }

    /// Returns the number of subscriptions made so far, which a reload's journal records (milestone 7 design
    /// 11.5). For the runtime.
    public long subscriptionCount() {
        return subscriptions;
    }

    /// Puts back `formerEntries`, the array of entries a reload's journal recorded, without those cancelled
    /// since, and `formerCount`, the number of subscriptions made then: the rollback of the reload (milestone 7
    /// design 11.5). The entries made since are dropped; the caller cancels the subscriptions among them. For
    /// the runtime.
    public void reinstate(Subscription[] formerEntries, long formerCount) {
        var active = new ArrayList<Subscription>();
        for (var entry : formerEntries) {
            if (!entry.isCancelled()) {
                active.add(entry);
            }
        }
        entries = active.size() == formerEntries.length ? formerEntries : active.toArray(new Subscription[0]);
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
}
