package be.imgn.script.internal.runtime;

import be.imgn.script.ScriptTrap;
import be.imgn.script.internal.codegen.ModuleClassEmitter;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import org.jspecify.annotations.Nullable;

/// The one way the host enters script code (design 5.3): a module initialiser, an exported function called from
/// Java (a typed entry point or a boxed call), a snippet handle and an evaluation. A host entry turns a
/// [StackOverflowError] raised by script code into a [be.imgn.script.TrapKind#CALL_DEPTH_EXCEEDED] trap; a
/// [ScriptTrap] passes through unchanged.
///
/// It keeps its VM's [HostEntryState] consistent (milestone 5 design 8.6). On entry it records the depth of the pin
/// stack, and the outermost entry recounts the counts first if they are dirty. Whatever leaves it by an exception, it
/// first clears the reference registers (milestone 4 design 7.4: a stack overflow can strike between a function's
/// register writes and its caller's reads, and must not leave a host object reachable through them), unwinds the pin
/// stack to the recorded depth, so that a trap in a nested entry undoes only that entry's protections, and marks the
/// counts dirty unless it is an ordinary trap, whose script frames released their counted references (design 8.6).
///
/// It is built from method handle combinators, so that no Java code catches the error: the handlers run once the
/// stack has unwound to the entry.
final class HostEntry {

    private static final MethodHandle CALL_DEPTH_TRAP;

    private static final MethodHandle ENTER;

    private static final MethodHandle EXIT;

    /// The entry and exit of a metered VM's host entries, which unmetered entries do not reach (milestone 8 design
    /// MT6).
    private static final MethodHandle ENTER_METERED;

    private static final MethodHandle EXIT_METERED;

    /// The entry of a metered VM's host raise, which lets its dispatch grant per-module shares (milestone 8 design
    /// ED2).
    private static final MethodHandle ENTER_RAISE;

    private static final MethodHandle ABANDON;

    static {
        try {
            var lookup = MethodHandles.lookup();
            CALL_DEPTH_TRAP = lookup.findStatic(
                    CallDepth.class, "trap", MethodType.methodType(ScriptTrap.class, StackOverflowError.class));
            ENTER = lookup.findVirtual(HostEntryState.class, "enter", MethodType.methodType(int.class));
            EXIT = lookup.findVirtual(HostEntryState.class, "exit", MethodType.methodType(void.class));
            ENTER_METERED = lookup.findVirtual(
                    HostEntryState.class, "enterMetered", MethodType.methodType(int.class, String.class));
            EXIT_METERED = lookup.findVirtual(HostEntryState.class, "exitMetered", MethodType.methodType(void.class));
            ENTER_RAISE = lookup.findVirtual(HostEntryState.class, "enterRaise", MethodType.methodType(int.class));
            ABANDON = lookup.findVirtual(
                    HostEntryState.class,
                    "abandonEntry",
                    MethodType.methodType(void.class, Throwable.class, int.class));
        } catch (ReflectiveOperationException exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }

    private HostEntry() {}

    /// Returns `target` wrapped as a host entry into the VM whose state is `state`: of the same type, it throws the
    /// `call depth exceeded` trap where `target` throws a [StackOverflowError], and handles every throwable that
    /// leaves it as the class comment says before it rethrows it. The call's budget goes to no module.
    static MethodHandle wrap(MethodHandle target, HostEntryState state) {
        return wrap(target, state, (String) null);
    }

    /// Returns `target` wrapped as [#wrap(MethodHandle, HostEntryState)] does, the budget of a call it begins
    /// granted to the module `owner`, `null` for none (milestone 8 design TR2).
    static MethodHandle wrap(MethodHandle target, HostEntryState state, @Nullable String owner) {
        var enter = state.meter() == null
                ? ENTER.bindTo(state)
                : MethodHandles.insertArguments(ENTER_METERED, 0, state, owner);
        return wrapEntering(target, state, enter);
    }

    /// Returns `target`, a host raise's dispatch, wrapped as [#wrap(MethodHandle, HostEntryState)] does; in a
    /// metered VM, an outermost raise, or one a transaction's action makes directly, grants a share to each module
    /// whose handlers it runs (milestone 8 design ED1, ED2).
    static MethodHandle wrapRaise(MethodHandle target, HostEntryState state) {
        return wrapEntering(target, state, (state.meter() == null ? ENTER : ENTER_RAISE).bindTo(state));
    }

    /// Returns `target` wrapped as [#wrap(MethodHandle, HostEntryState)] does, entering through `enter`, `()I`,
    /// which returns the pin stack's depth.
    private static MethodHandle wrapEntering(MethodHandle target, HostEntryState state, MethodHandle enter) {
        var type = target.type();
        var trap = MethodHandles.filterReturnValue(
                CALL_DEPTH_TRAP, MethodHandles.throwException(type.returnType(), ScriptTrap.class));
        var overflowHandler = MethodHandles.dropArguments(trap, 1, type.parameterList());
        var trapping = MethodHandles.catchException(target, StackOverflowError.class, overflowHandler);
        // (int, A...)R: the target, after the pin stack's depth on entry.
        var withDepth = MethodHandles.dropArguments(trapping, 0, int.class);
        var throwableHandler =
                MethodHandles.dropArguments(abandonThenRethrow(state, type.returnType()), 2, type.parameterList());
        var guarded = MethodHandles.catchException(withDepth, Throwable.class, throwableHandler);
        var exiting = MethodHandles.tryFinally(guarded, exitCleanup(state, type.returnType()));
        // (A...)R: enters, passing the depth enter() returns to the rest.
        return MethodHandles.foldArguments(exiting, enter);
    }

    /// Returns the handler `(Throwable, int)R` that abandons the entry, the `int` being the pin stack's depth on entry,
    /// then rethrows the throwable.
    private static MethodHandle abandonThenRethrow(HostEntryState state, Class<?> returnType) {
        // (Throwable, int)V: abandons, the throwable deciding whether the counts are dirty.
        var abandoning = ABANDON.bindTo(state);
        // (Throwable, int)R: rethrows the throwable.
        var rethrow =
                MethodHandles.dropArguments(MethodHandles.throwException(returnType, Throwable.class), 1, int.class);
        return MethodHandles.foldArguments(rethrow, abandoning);
    }

    /// Returns the cleanup of [MethodHandles#tryFinally], which runs however the entry ends: it counts the entry as
    /// left and passes the result on, `(Throwable)V` for a `void` entry, `(Throwable, R)R` otherwise.
    private static MethodHandle exitCleanup(HostEntryState state, Class<?> returnType) {
        var exit = (state.meter() == null ? EXIT : EXIT_METERED).bindTo(state);
        if (returnType == void.class) {
            return MethodHandles.dropArguments(exit, 0, Throwable.class);
        }
        var passResult = MethodHandles.dropArguments(MethodHandles.identity(returnType), 0, Throwable.class);
        return MethodHandles.foldArguments(passResult, exit);
    }

    /// Runs the module initialiser of the unit defined by `loader` through a host entry into the VM whose state is
    /// `state`.
    ///
    /// @throws ScriptTrap if the initialiser traps
    static void runInitializer(ScriptClassLoader loader, String moduleName, HostEntryState state) {
        // A Runnable proxy lets the initialiser run without the engine's Java code catching Throwable, as invoking a
        // MethodHandle directly would require. A ScriptTrap propagates unchanged.
        MethodHandleProxies.asInterfaceInstance(
                        Runnable.class, wrap(findInitializer(loader, moduleName), state, moduleName))
                .run();
    }

    private static MethodHandle findInitializer(ScriptClassLoader loader, String moduleName) {
        try {
            var moduleClass = loader.loadClass(ModuleClassEmitter.classNameOf(moduleName));
            return MethodHandles.lookup()
                    .findStatic(moduleClass, ScriptStacks.INITIALIZER_METHOD_NAME, MethodType.methodType(void.class));
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("generated module class is not loadable: " + moduleName, exception);
        }
    }
}
