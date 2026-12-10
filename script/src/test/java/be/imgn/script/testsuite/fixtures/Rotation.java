package be.imgn.script.testsuite.fixtures;

/// A rotation, mapped to the built-in `quat` by the standard engine (milestone 4 design 13.1).
///
/// @param x the first component of the vector part
/// @param y the second component of the vector part
/// @param z the third component of the vector part
/// @param w the scalar part
public record Rotation(float x, float y, float z, float w) {}
