package be.imgn.script.testsuite.fixtures;

/// An interface that the test engines do **not** declare, extending the declared [Named]: a result of this type is
/// seen as a `Named`, but a parameter or a field of this type accepts no `Named` value of a script, since a
/// `Named` need not be a `Disguise`.
public interface Disguise extends Named {}
