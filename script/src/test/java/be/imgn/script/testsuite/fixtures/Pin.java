package be.imgn.script.testsuite.fixtures;

/// A [Marker] that is a record: a point where a pin is. The standard engine declares it as the struct `Pin`, so it
/// is no class to scripts (milestone 4 design 8.4).
///
/// @param x the horizontal coordinate
/// @param y the vertical coordinate
public record Pin(int x, int y) implements Marker {}
