package be.imgn.script.testsuite.fixtures;

/// A [Marker] that is a record: a point where a pin is.
///
/// @param x the horizontal coordinate
/// @param y the vertical coordinate
public record Pin(int x, int y) implements Marker {}
