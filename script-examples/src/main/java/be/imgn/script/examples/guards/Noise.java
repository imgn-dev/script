package be.imgn.script.examples.guards;

/// A noise made on the wall during one tick, which guards within hearing range can hear.
///
/// @param position where the noise was made
/// @param source what made it, as a guard would describe it ("a falling pot")
public record Noise(int position, String source) {}
