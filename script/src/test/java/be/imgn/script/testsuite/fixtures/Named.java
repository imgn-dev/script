package be.imgn.script.testsuite.fixtures;

/// A declared interface, implemented by [Hero] and [Villain].
public interface Named {

    /// Returns a named object named `name`: a static method, which scripts call through `Named` only.
    static Named called(String name) {
        return () -> name;
    }

    /// Returns the name.
    String name();

    /// Returns `I am NAME`: a default method, visible through the declared classes that implement `Named`.
    default String greeting() {
        return "I am " + name();
    }
}
