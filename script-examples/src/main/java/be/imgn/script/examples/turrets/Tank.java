package be.imgn.script.examples.turrets;

/// A heavy, slow drone, whose armour takes part of every hit.
public final class Tank extends Drone {

    /// A tank's hit points when it takes off.
    private static final int HIT_POINTS = 6;

    /// How much of each hit the armour stops.
    private static final int ARMOUR = 1;

    Tank(String name, Vector3 position, Vector3 velocity) {
        super(name, position, velocity, HIT_POINTS);
    }

    /// {@return how much of each hit the tank's armour stops}
    public int armour() {
        return ARMOUR;
    }
}
