package be.imgn.script.testsuite.fixtures;

/// The common superclass of [Entity] and [Villain], which the test engines do **not** declare: scripts never name
/// it, and its members are not visible through its declared subclasses.
public abstract class BaseObject implements Tagged {

    /// Returns `"base object"`; declared only by this undeclared class.
    public String kind() {
        return "base object";
    }
}
