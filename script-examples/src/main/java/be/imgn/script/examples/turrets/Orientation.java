package be.imgn.script.examples.turrets;

/// A rotation of the game's world as a unit quaternion, the host's own class. The host maps it to the script type
/// `quat`.
///
/// @param x the x component of the rotation's axis, scaled by the sine of half its angle
/// @param y the y component of the rotation's axis, scaled by the sine of half its angle
/// @param z the z component of the rotation's axis, scaled by the sine of half its angle
/// @param w the cosine of half the rotation's angle
public record Orientation(float x, float y, float z, float w) {

    /// The rotation that turns nothing: a turret facing north, along the z axis.
    static final Orientation NORTH = new Orientation(0, 0, 0, 1);

    /// The heading of a rotation about the vertical axis, in whole degrees from north, positive towards the east, as
    /// the host's display shows it. [StrictMath] gives the same result on every machine.
    ///
    /// @return the heading, from -180 to 180
    int headingDegrees() {
        return (int) Math.round(Math.toDegrees(2 * StrictMath.atan2(y, w)));
    }
}
