package be.imgn.script.examples.turrets;

/// A drone of the attacking wave. It flies in a straight line, one step of its velocity per tick, towards the base at
/// the origin, and crashes into it unless the turrets shoot it down first. The host declares the class and both its
/// subclasses, so a script can match a drone by its type: the class is sealed and abstract, so the arms for [Scout]
/// and [Tank] cover every drone.
///
/// Scripts see the public members. Moving a drone and crashing it are the host's, so those members are not public.
public abstract sealed class Drone permits Scout, Tank {

    private final String name;
    private final Vector3 velocity;
    private Vector3 position;
    private int hitPoints;

    Drone(String name, Vector3 position, Vector3 velocity, int hitPoints) {
        this.name = name;
        this.position = position;
        this.velocity = velocity;
        this.hitPoints = hitPoints;
    }

    /// {@return the drone's name}
    public String name() {
        return name;
    }

    /// {@return where the drone is, which scripts receive as a `vec3`}
    public Vector3 position() {
        return position;
    }

    /// {@return how much damage the drone can still take}
    public int hitPoints() {
        return hitPoints;
    }

    /// {@return whether the drone is out of the battle: shot down, or crashed into the base}
    public boolean isDown() {
        return hitPoints == 0;
    }

    /// Takes a hit from a turret.
    ///
    /// @param damage the damage the hit does
    public void hit(int damage) {
        hitPoints = Math.max(0, hitPoints - damage);
    }

    /// Flies one tick further. Host only.
    void move() {
        position = position.plus(velocity);
    }

    /// Crashes the drone into the base, which takes it out of the battle. Host only.
    void crash() {
        hitPoints = 0;
    }
}
