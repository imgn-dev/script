package be.imgn.script.testsuite.fixtures;

/// A sealed interface whose permitted classes are all final (milestone 4 design 13.1): the standard engine
/// declares [Circle] and [Square], and [Triangle] only on request, so that a `match` over a `Shape` needs a
/// catch-all unless a file declares all three.
public sealed interface Shape permits Circle, Square, Triangle {}
