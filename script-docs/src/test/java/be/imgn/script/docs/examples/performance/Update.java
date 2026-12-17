package be.imgn.script.docs.examples.performance;

/// The signature of the script function `swarm.update`.
@FunctionalInterface
public interface Update {
    /// Advances the swarm by `dt` seconds.
    ///
    /// @param dt the seconds since the last frame
    void update(float dt);
}
