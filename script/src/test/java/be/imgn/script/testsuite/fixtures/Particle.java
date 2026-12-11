package be.imgn.script.testsuite.fixtures;

/// A particle, declared as the struct `Particle` by the standard engine: the element type of the host arrays of the
/// suite (milestone 5 design 6), whose columns are `position.x`, `position.y`, `position.z`, `velocity.x`,
/// `velocity.y`, `velocity.z` and `alive`.
///
/// @param position where the particle is
/// @param velocity how far it moves in a step
/// @param alive whether it still moves
public record Particle(Position position, Position velocity, boolean alive) {}
