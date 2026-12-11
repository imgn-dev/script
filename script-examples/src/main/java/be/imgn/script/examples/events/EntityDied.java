package be.imgn.script.examples.events;

/// Raises the event `entityDied(Monster)`, which the host implements with `vm.event`.
@FunctionalInterface
public interface EntityDied {

    /// Runs every handler of the event, in order.
    ///
    /// @param monster the monster that died
    void raise(Monster monster);
}
