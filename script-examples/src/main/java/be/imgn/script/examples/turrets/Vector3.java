package be.imgn.script.examples.turrets;

/// A point or a direction of the game's world, the host's own vector class. The host maps it to the script type
/// `vec3`, so a script's `vec3` value crosses to Java as a `Vector3` and back, field by field.
///
/// @param x the east-west coordinate
/// @param y the height
/// @param z the north-south coordinate
public record Vector3(float x, float y, float z) {

    /// {@return this point moved by `offset`}
    ///
    /// @param offset how far to move
    Vector3 plus(Vector3 offset) {
        return new Vector3(x + offset.x, y + offset.y, z + offset.z);
    }

    @Override
    public String toString() {
        return "(" + x + ", " + y + ", " + z + ")";
    }
}
