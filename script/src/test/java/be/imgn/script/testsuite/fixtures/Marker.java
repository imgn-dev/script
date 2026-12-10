package be.imgn.script.testsuite.fixtures;

/// A sealed interface that permits a class, [Flag], and a record, [Pin] (milestone 4 design 8.4): once records
/// are declared as structs, `Pin` is no class to scripts, and a `match` over a `Marker` needs a catch-all.
public sealed interface Marker permits Flag, Pin {}
