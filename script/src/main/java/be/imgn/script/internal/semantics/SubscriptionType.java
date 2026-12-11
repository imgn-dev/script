package be.imgn.script.internal.semantics;

/// The type `Subscription` (milestone 6 design 9.3): the handle of a handler subscribed to an event, which
/// `events.e.subscribe(f)` returns and whose one member `cancel()` deactivates it. A handle is a reference
/// scalar that is not counted: copies refer to the same subscription, which the event's registry, not the
/// handle, holds. It has no `==`, no text form, cannot be a map key, nullable, or crossed to the host.
public enum SubscriptionType implements Type {
    SUBSCRIPTION;

    /// The name scripts write the type with.
    public static final String NAME = "Subscription";

    @Override
    public String displayName() {
        return NAME;
    }
}
