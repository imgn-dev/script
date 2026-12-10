package be.imgn.script.examples.turrets;

/// The turrets' score for the wave. The host declares the record as the engine's struct `Tally` and defines the
/// global variable `score` of that type: the script adds to its fields as the turrets fire, and the host reads the
/// whole record when the wave is over.
///
/// @param shots how many shots the turrets fired
/// @param damage how much damage the shots did
/// @param downed how many drones they shot down
public record Tally(int shots, int damage, int downed) {}
