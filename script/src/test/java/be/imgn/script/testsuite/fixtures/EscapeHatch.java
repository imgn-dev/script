package be.imgn.script.testsuite.fixtures;

/// The superclass of [Escapes], which the test engines do **not** declare: its public method is inherited by a
/// declared class but not visible through it.
public abstract class EscapeHatch {

    /// Returns `"hatch"`; declared only by this undeclared class.
    public String hatch() {
        return "hatch";
    }
}
