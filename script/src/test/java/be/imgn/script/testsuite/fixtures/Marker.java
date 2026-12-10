package be.imgn.script.testsuite.fixtures;

/// A sealed interface that permits a class, [Flag], and a record, [Pin] (milestone 4 design 8.4): the engines declare
/// `Pin` as a struct, so it is no class to scripts, and a `match` over a `Marker` needs a catch-all.
public sealed interface Marker permits Flag, Pin {}
