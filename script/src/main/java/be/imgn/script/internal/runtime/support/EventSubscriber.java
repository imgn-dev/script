package be.imgn.script.internal.runtime.support;

/// The subscriber of one event for one installation of a module (milestone 6 design 9.3, 9.5): the linkage entry
/// through which the module's code subscribes handlers to the event's registry, with the installation as their
/// owner, so that the subscriptions are cancelled if that installation fails (design 2.5 rule 3).
///
/// Used on the VM's thread only.
public final class EventSubscriber {

    private final EventRegistry registry;
    private final String owner;
    private final int ownerIndex;
    private final long installation;

    /// Creates the subscriber of the event of `registry` for the module `owner`, of index `ownerIndex` in the
    /// VM, in its installation `installation`.
    public EventSubscriber(EventRegistry registry, String owner, int ownerIndex, long installation) {
        this.registry = registry;
        this.owner = owner;
        this.ownerIndex = ownerIndex;
        this.installation = installation;
    }

    /// Subscribes `handler`, borrowed, to the event (design 9.3, F9), and returns the new subscription, active
    /// from the return: the registry retains the handler (a heap copy of a scoped value) after it allocates
    /// what it needs.
    public Subscription subscribe(FunctionValue handler) {
        return registry.subscribe(handler, owner, ownerIndex, installation);
    }
}
