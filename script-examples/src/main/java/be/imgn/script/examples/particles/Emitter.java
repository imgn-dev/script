package be.imgn.script.examples.particles;

/// The script function `emitter.spawn(x: f32, y: f32, vx: f32, vy: f32) -> bool`, which the host implements in Java.
///
/// No collection crosses between scripts and Java, so a script hands a spark over as its scalars, and the host writes
/// them into its own columns.
@FunctionalInterface
public interface Emitter {

    /// Adds a spark that flies, in the place of a dead one or after the last one.
    ///
    /// @param x the spark's horizontal position
    /// @param y the spark's height
    /// @param vx the spark's horizontal velocity
    /// @param vy the spark's vertical velocity
    /// @return whether there was room for the spark; it is lost otherwise
    boolean spawn(float x, float y, float vx, float vy);
}
