package be.imgn.script.testsuite.fixtures;

/// A record without components, which the standard engine declares as the struct `Blank`: a struct without
/// fields, which only the engine can declare, since a script struct needs at least one.
public record Blank() {}
