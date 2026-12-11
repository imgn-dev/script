package be.imgn.script.examples.events;

/// Raises the event `entityHit(Monster, i32)`, which the host implements with `vm.event`.
@FunctionalInterface
public interface EntityHit {

    /// Runs every handler of the event, in order.
    ///
    /// @param monster the monster that was hit
    /// @param damage the damage it took
    void raise(Monster monster, int damage);
}
