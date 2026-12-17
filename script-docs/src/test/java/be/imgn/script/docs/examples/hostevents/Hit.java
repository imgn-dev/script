package be.imgn.script.docs.examples.hostevents;

/// A blow about to land, which the handlers of `combat.hit` may soften before the game applies it.
public final class Hit {

    private final String target;
    private int damage;

    /// Creates a blow of `damage` points against `target`.
    public Hit(String target, int damage) {
        this.target = target;
        this.damage = damage;
    }

    /// Returns the name of the character hit.
    public String target() {
        return target;
    }

    /// Returns the damage the blow deals now.
    public int damage() {
        return damage;
    }

    /// Takes up to `points` off the damage.
    public void reduce(int points) {
        damage = Math.max(damage - points, 0);
    }
}
