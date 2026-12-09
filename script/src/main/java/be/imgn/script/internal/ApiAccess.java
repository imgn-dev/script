package be.imgn.script.internal;

import be.imgn.script.CompilationException;
import be.imgn.script.DefinitionsChangedException;
import be.imgn.script.Diagnostic;
import be.imgn.script.Engine;
import be.imgn.script.ScriptTrap;
import be.imgn.script.TrapKind;
import be.imgn.script.Vm;
import be.imgn.script.internal.runtime.VmRuntime;
import java.lang.invoke.MethodHandles;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Gives internal code access to the package-private members of the public API: the constructors of the exceptions
/// the runtime throws, and the internal state behind a [Vm].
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

    /// Creates the public API's exceptions that internal code throws, and reaches the internal state of its objects.
    public interface Factory {

        ScriptTrap newScriptTrap(TrapKind kind);

        /// Creates a trap whose script frames come from `cause`, the error raised where the fault happened.
        ScriptTrap newScriptTrap(TrapKind kind, Throwable cause);

        /// Creates a trap caused by `cause` whose script frames come from the stack where it is created: for a fault
        /// raised while the script frames that caused it are still on the stack (milestone 2 design 9).
        ScriptTrap newScriptTrapAtCaller(TrapKind kind, Throwable cause);

        DefinitionsChangedException newDefinitionsChangedException(String definitionName, String message);

        /// Creates the exception for the compile errors of a snippet compiled on the VM's thread, when a handle
        /// relinks or the VM evaluates a snippet; `diagnostics` may be in any order.
        CompilationException newCompilationException(String sourceName, List<Diagnostic> diagnostics);

        /// Returns the runtime behind `vm`, for the script test suite, which installs units compiled with its own
        /// source names through the internal entry points.
        VmRuntime runtimeOf(Vm vm);
    }
}
