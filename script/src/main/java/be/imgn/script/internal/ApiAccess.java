package be.imgn.script.internal;

import be.imgn.script.Engine;
import be.imgn.script.ScriptTrap;
import be.imgn.script.TrapKind;
import java.lang.invoke.MethodHandles;
import org.jspecify.annotations.Nullable;

/// Gives internal code access to the package-private constructor of [ScriptTrap], which the runtime library throws.
///
/// The public exceptions have no public constructors, so hosts cannot create them and the API does not grow a
/// constructor it would have to keep. `be.imgn.script` registers the one [Factory] when [Engine] is initialised, which
/// always happens before anything is compiled or run; [#factory()] forces that initialisation in case internal code
/// runs first (the pattern of the JDK's shared secrets).
public final class ApiAccess {

    private static volatile @Nullable Factory registeredFactory;

    private ApiAccess() {}

    /// Registers the factory; called once, by [Engine]'s static initialiser.
    public static void register(Factory factory) {
        registeredFactory = factory;
    }

    public static Factory factory() {
        var factory = registeredFactory;
        if (factory == null) {
            ensureEngineInitialized();
            factory = registeredFactory;
        }
        if (factory == null) {
            throw new IllegalStateException("the public API did not register its factory");
        }
        return factory;
    }

    private static void ensureEngineInitialized() {
        try {
            MethodHandles.lookup().ensureInitialized(Engine.class);
        } catch (IllegalAccessException exception) {
            throw new IllegalStateException("cannot initialise " + Engine.class.getName(), exception);
        }
    }

    /// Creates the public API's exceptions that internal code throws.
    public interface Factory {

        ScriptTrap newScriptTrap(TrapKind kind);

        /// Creates a trap whose script frames come from `cause`, the error raised where the fault happened.
        ScriptTrap newScriptTrap(TrapKind kind, Throwable cause);
    }
}
