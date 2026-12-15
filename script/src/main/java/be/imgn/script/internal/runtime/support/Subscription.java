package be.imgn.script.internal.runtime.support;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.Nullable;

/// An entry of an event's registry (milestone 6 design 9.6), and the scripts' `Subscription` handle of it
/// (design 9.3): a handler the registry calls when the event is raised, with what orders it among the others and
/// whether it is still active. A declared handler's entry holds its installation's immortal value; a
/// subscription's holds a counted reference to its handler (F9), until it is cancelled. The entry changes only
/// when it is cancelled, so the registry's arrays can share it, and a handle is not counted: copies of it refer to
/// the same subscription, which the registry, not the handle, holds.
///
/// Entries are ordered by the installation of their owner (the order in which installations began), then, within
/// it, the declared handlers in declaration order before the subscriptions in subscription order (design 9.5).
///
/// Used on the VM's thread only.
public final class Subscription {

    /// The registry of the entry's event; `null` for a cancelled marker a load made, which has no event.
    private final @Nullable EventRegistry registry;

    /// What the dispatch's fast path reads, next to the registry, which it also reads (milestone 8 design ED3): the
    /// value while the registry's entries take that path ([EventRegistry#isFast()]), `null` otherwise, when the
    /// dispatch looks further.
    private @Nullable FunctionValue live;

    private final String owner;

    /// The index of the owner in the VM (milestone 8 design ED1), [ModuleIndex#NONE] for a cancelled marker.
    private final int ownerIndex;

    private final long installation;
    private final boolean subscribed;
    private final long sequence;

    /// The handler's function value; `null` once the entry is cancelled, so that a handle kept in VM state holds
    /// no function value and no capture (F9).
    private @Nullable FunctionValue value;

    /// Creates an active entry of the registry `registry` holding `value`, owned by the module `owner`, of index
    /// `ownerIndex`, in its
    /// installation `installation`, at position `sequence` among the installation's declared handlers, or among
    /// its subscriptions if `subscribed`.
    Subscription(
            EventRegistry registry,
            FunctionValue value,
            String owner,
            int ownerIndex,
            long installation,
            boolean subscribed,
            long sequence) {
        this.registry = registry;
        this.value = value;
        refresh();
        this.owner = owner;
        this.ownerIndex = ownerIndex;
        this.installation = installation;
        this.subscribed = subscribed;
        this.sequence = sequence;
    }

    /// Creates a cancelled entry without event or owner: what a load gives the handles to a subscription that was
    /// cancelled when it was saved (milestone 7 design 4.6, m22).
    private Subscription() {
        this.registry = null;
        this.value = null;
        this.owner = "";
        this.ownerIndex = ModuleIndex.NONE;
        this.installation = 0;
        this.subscribed = true;
        this.sequence = 0;
    }

    /// Returns a new cancelled marker: a cancelled subscription without event or owner, which the handles of a
    /// loaded save share where the saved subscription was cancelled (milestone 7 design 4.6), so that `cancel`
    /// through any of them stays a no-op. For the runtime.
    public static Subscription cancelledMarker() {
        return new Subscription();
    }

    /// Sets the handler of a new subscription, retained, before the registry publishes it.
    void hold(FunctionValue retained) {
        value = retained;
        refresh();
    }

    /// Cancels the subscription (design 9.3, F9): replaces the registry's array by one without the entry, then
    /// marks it cancelled, releases its handler and clears the entry's reference to it, in that order (R8: allocate
    /// before changing, publish before releasing), so that no dispatch, running or to come, calls it again. A
    /// dispatch that is calling it protects the handler until the call ends. In a metered VM, the copy of the array
    /// is charged first, `entries / 16` steps and its bytes (milestone 8 design 4.3, AL2), and the subscription's
    /// bytes leave the VM's size (VS2). Cancelling a cancelled subscription does nothing.
    public void cancel() {
        var current = value;
        if (current == null) {
            return;
        }
        var active = requireNonNull(registry, "the registry of an active entry");
        var meter = active.meter();
        if (meter != null) {
            meter.chargeWork(active.entries().length);
            meter.allocate(Meter.subscriptionAllocation(active.entries().length));
        }
        active.remove(this);
        value = null;
        live = null;
        deactivated();
        if (subscribed && meter != null) {
            meter.shrink(Meter.SUBSCRIPTION_BYTES + Meter.referenceBytes(current));
        }
        FunctionValue.release(current);
    }

    /// Cancels the entry, which an installation that failed owns or whose handler that installation created
    /// (design 2.5 rule 3), once the registry no longer lists it, releasing its handler if `release`: not while
    /// the VM's counts are dirty, which the next recount sets without the entry.
    void withdraw(boolean release) {
        var current = value;
        value = null;
        live = null;
        if (current != null) {
            deactivated();
        }
        if (release) {
            FunctionValue.release(current);
        }
    }

    /// Sets the handler of this active subscription to `handler`, its value rebuilt by a reload (milestone 7 design
    /// 11.2, R2-S2), held as it is: the reload's recount sets its holders. For the runtime.
    ///
    /// @throws IllegalStateException if the subscription is cancelled
    public void replaceHandler(FunctionValue handler) {
        if (value == null) {
            throw new IllegalStateException("a cancelled subscription has no handler to replace");
        }
        value = handler;
        refresh();
    }

    /// Cancels this subscription without releasing its handler, whose holders the reload's recount sets
    /// (milestone 7 design 11.2): a reload whose migration cancels its handler's function. For the runtime.
    public void cancelUncounted() {
        if (value != null) {
            requireNonNull(registry, "the registry of an active entry").remove(this);
            value = null;
            live = null;
            deactivated();
        }
    }

    /// Gives this subscription back `formerHandler`, the handler it had before a reload replaced it or cancelled
    /// it, which the reload's rollback undoes (milestone 7 design 11.5): its registry lists it again once the
    /// rollback puts the registry's array back. For the runtime.
    public void reinstateHandler(FunctionValue formerHandler) {
        var wasCancelled = value == null;
        value = formerHandler;
        if (wasCancelled && subscribed && registry != null) {
            registry.counts().activated(ownerIndex);
        }
        refresh();
    }

    /// Counts this entry, if it is a subscription, as no longer active in its owner's count (milestone 8 design
    /// AL7).
    private void deactivated() {
        if (subscribed && registry != null) {
            registry.counts().deactivated(ownerIndex);
        }
    }

    /// Returns the handler's function value, `null` if the entry is cancelled.
    public @Nullable FunctionValue value() {
        return value;
    }

    /// Returns the registry of the entry, which an active entry has.
    /// Returns the value the dispatch's fast path reads: the value, or `null` when the dispatch looks further.
    @Nullable
    FunctionValue liveValue() {
        return live;
    }

    /// Sets the value the dispatch's fast path reads from the value and the registry's state.
    void refresh() {
        var active = registry;
        refresh(active != null && active.isFast());
    }

    /// Sets the value the dispatch's fast path reads from the value, `fast` telling whether the registry's entries
    /// take that path.
    void refresh(boolean fast) {
        var wanted = fast ? value : null;
        if (live != wanted) {
            live = wanted;
        }
    }

    EventRegistry registry() {
        return requireNonNull(registry, "the registry of an active entry");
    }

    /// Returns the path of the event whose registry holds the entry. For the runtime.
    ///
    /// @throws NullPointerException for a cancelled marker, which has no event
    public String eventPath() {
        return requireNonNull(registry, "the registry of a cancelled marker").path();
    }

    /// Returns the name of the module that owns the entry.
    public String owner() {
        return owner;
    }

    /// Returns the index of the module that owns the entry (milestone 8 design ED1).
    public int ownerIndex() {
        return ownerIndex;
    }

    /// Returns the sequence number of the owner's installation, in the order installations began.
    public long installation() {
        return installation;
    }

    /// Returns the entry's position among its installation's declared handlers, or among the subscriptions made
    /// to its event if it is a subscription.
    long sequence() {
        return sequence;
    }

    /// Returns whether the entry is a subscription, rather than a declared handler.
    public boolean isSubscribed() {
        return subscribed;
    }

    /// Returns whether the entry is cancelled: the dispatcher skips it.
    public boolean isCancelled() {
        return value == null;
    }

    /// Returns whether this entry comes before `other` in dispatch order.
    boolean precedes(Subscription other) {
        if (installation != other.installation) {
            return installation < other.installation;
        }
        if (subscribed != other.subscribed) {
            return !subscribed;
        }
        return sequence < other.sequence;
    }
}
