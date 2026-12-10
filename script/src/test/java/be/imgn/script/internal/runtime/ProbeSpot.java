package be.imgn.script.internal.runtime;

/// A record [ClassInitialisationProbe]'s engine declares as a struct, which [ProbeGadget] returns, so that the
/// probe reads records from Java deep in its recursion (milestone 4 design 8.2, 10.4).
///
/// @param x the first coordinate
/// @param y the second coordinate
public record ProbeSpot(float x, float y) {}
