package be.imgn.script.testsuite.fixtures;

/// Another library's position, mapped to `vec3` after [Position], so that it is not the primary record of `vec3`
/// (milestone 4 design 8.3).
///
/// @param x the first coordinate
/// @param y the second coordinate
/// @param z the third coordinate
public record AltPosition(float x, float y, float z) {}
