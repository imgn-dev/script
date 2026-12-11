package be.imgn.script.examples.particles;

/// A point or a velocity in the plane of the sparks. The host declares it as the script's struct `Vector`; in the
/// host array, each of its components is a column of its own.
///
/// @param x the horizontal coordinate
/// @param y the height
public record Vector(float x, float y) {}
