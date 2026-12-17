package be.imgn.script.docs.examples.hostevents;

/// The Java face of the event `combat.hit`.
public interface HitEvent {

    /// Raises the event.
    void raise(Hit hit);
}
