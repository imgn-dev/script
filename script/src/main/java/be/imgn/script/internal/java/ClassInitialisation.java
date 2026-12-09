package be.imgn.script.internal.java;

import java.util.List;

/// Initialises the declared classes when the engine is built (milestone 3 design 1.2), on the host's thread and
/// at the host's depth: a static initialiser that fails with a [StackOverflowError] marks its class unusable for
/// the rest of the process, and a hostile script could otherwise recurse to near the end of the stack and then
/// make the first use of a declared class.
final class ClassInitialisation {

    private ClassInitialisation() {}

    /// Initialises `declaredClasses`, in their order. A failing static initialiser throws the JVM's error, such as
    /// an [ExceptionInInitializerError].
    ///
    /// @throws IllegalStateException if the class loader of a declared class does not find it by its name, or
    ///     finds another class, which then would have been initialised instead
    static void initialise(List<DeclaredClass> declaredClasses) {
        for (var declaredClass : declaredClasses) {
            var javaClass = declaredClass.javaClass();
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
