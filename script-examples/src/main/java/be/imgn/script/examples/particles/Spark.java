package be.imgn.script.examples.particles;

/// One spark, the element type of the host array `particles`. The host never builds a `Spark`: it keeps the sparks
/// as columns, one array per scalar of this record in component order (the position's `x` and `y`, the velocity's
/// `x` and `y`, then `alive`), and scripts read and write them as values of the struct `Spark`.
///
/// @param position where the spark is
/// @param velocity how far the spark moves each second
/// @param alive whether the spark still flies: a spark that landed stays in the columns, dead, until a new one
///     takes its place
public record Spark(Vector position, Vector velocity, boolean alive) {}
