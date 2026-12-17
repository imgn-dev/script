package be.imgn.script.internal.runtime.support;

import java.util.Arrays;

/// The active subscriptions each module of a VM owns, all events together, by module index (milestone 8 design
/// AL7, plan refinement 18): changed only where a subscribed entry becomes active or stops being active (declared
/// handlers never count), so that no rollback or reload needs a recount; and, in a metered VM, the cap
/// [be.imgn.script.ResourceLimits#maxSubscriptions()] a `subscribe` checks before it changes anything.
///
/// Used on the VM's thread only.
public final class SubscriptionCounts {

    /// The modules a new table has room for before it grows.
    private static final int INITIAL_MODULES = 8;

    private int[] counts = new int[INITIAL_MODULES];

    /// The most active subscriptions one module may own; [Integer#MAX_VALUE] for no limit, always in an unmetered
    /// VM.
    private int cap = Integer.MAX_VALUE;

    /// Whether these are the counts of live coroutines by starting module (milestone 10 design 7.2), whose cap
    /// traps with `too many coroutines`, rather than of active subscriptions.
    private final boolean coroutines;

    /// Creates the counts of a VM without subscriptions, and without a cap.
    public SubscriptionCounts() {
        this(false);
    }

    private SubscriptionCounts(boolean coroutines) {
        this.coroutines = coroutines;
    }

    /// Creates the counts of the live coroutines of a VM by starting module (milestone 10 design 7.2), which has
    /// none, without a cap: the same bookkeeping as subscriptions, whose cap is
    /// [be.imgn.script.ResourceLimits#maxCoroutines()].
    public static SubscriptionCounts ofCoroutines() {
        return new SubscriptionCounts(true);
    }

    /// Sets the cap, which applies to the next `subscribe` (AL7: a cap on state, read as it is now).
    public void setCap(int maxSubscriptions) {
        cap = maxSubscriptions;
    }

    /// Returns the cap.
    public int cap() {
        return cap;
    }

    /// Checks that the module of index `moduleIndex` may own one more subscription.
    ///
    /// @throws be.imgn.script.ScriptTrap `too many subscriptions`, or `too many coroutines`, if it owns as many as
    ///     the cap allows
    void checkCap(int moduleIndex) {
        if (count(moduleIndex) >= cap) {
            throw coroutines ? Traps.tooManyCoroutines(cap) : Traps.tooManySubscriptions(cap);
        }
    }

    /// Counts a subscribed entry of the module of index `moduleIndex` that became active.
    public void activated(int moduleIndex) {
        if (moduleIndex >= counts.length) {
            counts = Arrays.copyOf(counts, Math.max(moduleIndex + 1, counts.length * 2));
        }
        counts[moduleIndex]++;
    }

    /// Counts a subscribed entry of the module of index `moduleIndex` that stopped being active.
    void deactivated(int moduleIndex) {
        counts[moduleIndex]--;
    }

    /// Sets every count to 0, keeping the room for modules: what a rebuild of the counts starts from.
    void clear() {
        Arrays.fill(counts, 0);
    }

    /// Returns the active subscriptions the module of index `moduleIndex` owns.
    public int count(int moduleIndex) {
        return moduleIndex < counts.length ? counts[moduleIndex] : 0;
    }

    /// Returns a copy of the counts, by module index, which [#restore(int[])] puts back: what a scheduler's journal
    /// records (milestone 10 design 7.4).
    int[] copy() {
        return Arrays.copyOf(counts, counts.length);
    }

    /// Puts back `recorded`, counts that [#copy()] returned and nothing else holds.
    void restore(int[] recorded) {
        counts = recorded;
    }
}
