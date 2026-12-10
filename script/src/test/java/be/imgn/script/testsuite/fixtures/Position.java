package be.imgn.script.testsuite.fixtures;

/// A position in space, mapped to the built-in `vec3` by the standard engine as its primary record (milestone 4
/// design 13.1).
///
/// @param x the first coordinate
/// @param y the second coordinate
/// @param z the third coordinate
public record Position(float x, float y, float z) {}
