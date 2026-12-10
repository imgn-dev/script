package be.imgn.script.internal.java;

import java.util.List;

/// Initialises the declared classes (milestone 3 design 1.2) and the struct records (milestone 4 design 8.4) when
/// the engine is built, on the host's thread and at the host's depth: a static initialiser that fails with a
/// [StackOverflowError] marks its class unusable for the rest of the process, and a hostile script could otherwise
/// recurse to near the end of the stack and then make the first use of a declared class.
final class ClassInitialisation {

    private ClassInitialisation() {}

    /// Initialises `classes`, the declared classes and the struct records, in their order. A failing static
    /// initialiser throws the JVM's error, such as an [ExceptionInInitializerError].
    ///
    /// @throws IllegalStateException if the class loader of one of them does not find it by its name, or
    ///     finds another class, which then would have been initialised instead
    static void initialise(List<Class<?>> classes) {
        for (var javaClass : classes) {
            Class<?> found;
            try {
                found = Class.forName(javaClass.getName(), true, javaClass.getClassLoader());
            } catch (ClassNotFoundException exception) {
                throw new IllegalStateException(
                        "cannot initialise " + javaClass.getName() + ": its class loader does not find it", exception);
            }
            if (found != javaClass) {
                throw new IllegalStateException("cannot initialise " + javaClass.getName()
                        + ": its class loader finds another class of that name");
            }
        }
    }
}
