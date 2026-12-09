package be.imgn.script.testsuite.fixtures;

/// An interface of [Escapes] that the test engines do **not** declare: its default method is inherited by a declared
/// class but not visible through it.
public interface EscapeRoute {

    /// Returns `"route"`; declared only by this undeclared interface.
    default String route() {
        return "route";
    }
}
