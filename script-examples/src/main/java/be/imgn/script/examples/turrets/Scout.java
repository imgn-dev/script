package be.imgn.script.examples.turrets;

/// A light, fast drone: one good hit downs it.
public final class Scout extends Drone {

    /// A scout's hit points when it takes off.
    private static final int HIT_POINTS = 2;

    Scout(String name, Vector3 position, Vector3 velocity) {
        super(name, position, velocity, HIT_POINTS);
    }
}
