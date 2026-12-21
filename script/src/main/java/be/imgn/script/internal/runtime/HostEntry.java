package be.imgn.script.internal.runtime;

import be.imgn.script.ScriptFunction;
import be.imgn.script.ScriptTrap;
import be.imgn.script.internal.codegen.ModuleClassEmitter;
import be.imgn.script.internal.runtime.support.FunctionValue;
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
/// As the outermost entry exits, last, it delivers the changes of watched values (milestone 9 design 3.3).
///
/// In a VM of a timed engine, it composes a timing layer inside all that (milestone 9 design 4.3): after the entry is
/// entered, so after a metered VM granted the call's share, and before it is exited, so before the delivery, which a
/// module is never charged for. The layer makes the entry's module the current one for its [Timer], and restores the
/// timer's module however the entry ends. A VM of an untimed engine gets no timing layer, and pays nothing for it.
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

    /// The position of [#ABANDON]'s argument that names the entry's function, after its receiver, the throwable
    /// and the depth.
    private static final int ABANDON_FUNCTION_ARGUMENT = 3;

    /// The entry and exit of the timing layer of a timed VM (milestone 9 design 4.3).
    private static final MethodHandle ENTER_TIMED;

    private static final MethodHandle ENTER_TIMED_CALLBACK;

    private static final MethodHandle EXIT_TIMED;

    static {
        try {
            var lookup = MethodHandles.lookup();
            CALL_DEPTH_TRAP = lookup.findStatic(
                    CallDepth.class,
                    "trap",
                    MethodType.methodType(ScriptTrap.class, StackOverflowError.class, ScriptStacks.Units.class));
            ENTER = lookup.findVirtual(HostEntryState.class, "enter", MethodType.methodType(int.class));
            EXIT = lookup.findVirtual(HostEntryState.class, "exit", MethodType.methodType(void.class, Throwable.class));
            ENTER_METERED = lookup.findVirtual(
                    HostEntryState.class, "enterMetered", MethodType.methodType(int.class, String.class));
            EXIT_METERED = lookup.findVirtual(
                    HostEntryState.class, "exitMetered", MethodType.methodType(void.class, Throwable.class));
            ENTER_RAISE = lookup.findVirtual(HostEntryState.class, "enterRaise", MethodType.methodType(int.class));
            ABANDON = lookup.findVirtual(
                    HostEntryState.class,
                    "abandonEntry",
                    MethodType.methodType(void.class, Throwable.class, int.class, ScriptFunction.class));
            ENTER_TIMED = lookup.findVirtual(
                    Timer.class, "enterEntry", MethodType.methodType(int.class, int.class, int.class));
            ENTER_TIMED_CALLBACK = lookup.findVirtual(
                    Timer.class, "enterCallback", MethodType.methodType(int.class, FunctionValue.class));
            EXIT_TIMED = lookup.findVirtual(Timer.class, "exitEntry", MethodType.methodType(void.class, int.class));
        } catch (ReflectiveOperationException exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }

    private HostEntry() {}

    /// Returns `target` wrapped as a host entry into the VM whose state is `state`: of the same type, it throws the
    /// `call depth exceeded` trap where `target` throws a [StackOverflowError], and handles every throwable that
    /// leaves it as the class comment says before it rethrows it. It runs code of no module, as a global-scope
    /// snippet does ([EntryPoint#snippet()]): the call's budget goes to no module.
    static MethodHandle wrap(MethodHandle target, HostEntryState state) {
        return wrap(target, state, EntryPoint.snippet());
    }

    /// Returns `target` wrapped as [#wrap(MethodHandle, HostEntryState)] does, as the entry point `entryPoint`: the
    /// budget of a call it begins is granted to its owner, if any (milestone 8 design TR2), and a timed VM charges
    /// its owner, or the module whose code runs when it has none.
    static MethodHandle wrap(MethodHandle target, HostEntryState state, EntryPoint entryPoint) {
        var enter = state.meter() == null
                ? ENTER.bindTo(state)
                : MethodHandles.insertArguments(ENTER_METERED, 0, state, entryPoint.owner());
        return wrapEntering(timedIfTiming(target, state, entryPoint), state, enter, entryPoint.function());
    }

    /// Returns `target`, a Java callback's call of a function value, `(FunctionValue, P...)R`, wrapped as
    /// [#wrap(MethodHandle, HostEntryState)] does: the call's budget goes to no module (milestone 8 design TR2),
    /// and a timed VM charges the module of the function the value denotes, read from its slot when it is
    /// called, and names the entry point after the function (milestone 9 design 4.2).
    static MethodHandle wrapCallback(MethodHandle target, HostEntryState state) {
        var timer = state.timer();
        var inner = timer == null ? target : timed(target, ENTER_TIMED_CALLBACK.bindTo(timer), timer);
        var enter = state.meter() == null
                ? ENTER.bindTo(state)
                : MethodHandles.insertArguments(ENTER_METERED, 0, state, null);
        return wrapEntering(inner, state, enter, null);
    }

    /// Returns `target`, a host raise's dispatch of the event `path`, wrapped as [#wrap(MethodHandle, HostEntryState)]
    /// does; in a metered VM, an outermost raise, or one a transaction's action makes directly, grants a share to
    /// each module whose handlers it runs (milestone 8 design ED1, ED2). Its handlers switch a timed VM's module
    /// themselves.
    static MethodHandle wrapRaise(MethodHandle target, HostEntryState state, String path) {
        var enter = (state.meter() == null ? ENTER : ENTER_RAISE).bindTo(state);
        return wrapEntering(timedIfTiming(target, state, EntryPoint.event(path)), state, enter, null);
    }

    /// Returns `target`, a tick of the VM's scheduler, wrapped as [#wrap(MethodHandle, HostEntryState)] does, as
    /// the entry point `tick` (milestone 10 design 7.1): in a metered VM, an outermost tick, or one a transaction's
    /// action makes directly, grants a share to each module whose coroutines it resumes, as a raise does for its
    /// handlers. The resumes switch a timed VM's module themselves.
    static MethodHandle wrapTick(MethodHandle target, HostEntryState state) {
        var enter = (state.meter() == null ? ENTER : ENTER_RAISE).bindTo(state);
        return wrapEntering(timedIfTiming(target, state, EntryPoint.tick()), state, enter, null);
    }

    /// Returns `target` with the timing layer of the entry point `entryPoint` if the VM whose state is `state` is
    /// timed, `target` itself otherwise.
    private static MethodHandle timedIfTiming(MethodHandle target, HostEntryState state, EntryPoint entryPoint) {
        var timer = state.timer();
        if (timer == null) {
            return target;
        }
        var owner = entryPoint.owner();
        var module = owner == null ? Timer.KEEP_MODULE : timer.moduleId(owner);
        var enter = MethodHandles.insertArguments(ENTER_TIMED, 0, timer, timer.entryPointId(entryPoint.name()), module);
        return timed(target, enter, timer);
    }

    /// Returns `target`, `(A...)R`, inside the timing layer of `timer` (milestone 9 design 4.3), of the same type:
    /// it enters through `enter`, which takes no argument or the first of `target`'s and returns the depth of the
    /// timer's stack, and exits the timer however `target` ends, restoring that depth. The layer stands behind the
    /// timer's guard: while the VM's timing is off, the handle calls `target` alone.
    private static MethodHandle timed(MethodHandle target, MethodHandle enter, Timer timer) {
        var returnType = target.type().returnType();
        // (int, A...)R: the target, after the timer's depth on entry.
        var withDepth = MethodHandles.dropArguments(target, 0, int.class);
        // (int)V: exits the timer, restoring the depth.
        var exit = EXIT_TIMED.bindTo(timer);
        MethodHandle cleanup;
        if (returnType == void.class) {
            // (Throwable, int)V
            cleanup = MethodHandles.dropArguments(exit, 0, Throwable.class);
        } else {
            // (Throwable, R, int)R: passes the result on, once the timer exited.
            var passResult = MethodHandles.dropArguments(
                    MethodHandles.dropArguments(MethodHandles.identity(returnType), 0, Throwable.class), 2, int.class);
            cleanup = MethodHandles.foldArguments(passResult, 2, exit);
        }
        // (A...)R: enters, passing the depth the timer's entry returns to the rest.
        var layer = MethodHandles.foldArguments(MethodHandles.tryFinally(withDepth, cleanup), enter);
        return MethodHandles.guardWithTest(timer.onTest(), layer, target);
    }

    /// Returns `target` wrapped as [#wrap(MethodHandle, HostEntryState)] does, entering through `enter`, `()I`,
    /// which returns the pin stack's depth; a trap leaving it names `function` as its entry point, unless it is
    /// `null` or the trap names one already.
    private static MethodHandle wrapEntering(
            MethodHandle target, HostEntryState state, MethodHandle enter, @Nullable ScriptFunction function) {
        var type = target.type();
        var trap = MethodHandles.filterReturnValue(
                MethodHandles.insertArguments(CALL_DEPTH_TRAP, 1, state.units()),
                MethodHandles.throwException(type.returnType(), ScriptTrap.class));
        var overflowHandler = MethodHandles.dropArguments(trap, 1, type.parameterList());
        var trapping = MethodHandles.catchException(target, StackOverflowError.class, overflowHandler);
        // (int, A...)R: the target, after the pin stack's depth on entry.
        var withDepth = MethodHandles.dropArguments(trapping, 0, int.class);
        var throwableHandler = MethodHandles.dropArguments(
                abandonThenRethrow(state, type.returnType(), function), 2, type.parameterList());
        var guarded = MethodHandles.catchException(withDepth, Throwable.class, throwableHandler);
        var exiting = MethodHandles.tryFinally(guarded, exitCleanup(state, type.returnType()));
        // (A...)R: enters, passing the depth enter() returns to the rest.
        return MethodHandles.foldArguments(exiting, enter);
    }

    /// Returns the handler `(Throwable, int)R` that abandons the entry, the `int` being the pin stack's depth on entry,
    /// then rethrows the throwable; a trap names `function` as its entry point, unless it is `null`.
    private static MethodHandle abandonThenRethrow(
            HostEntryState state, Class<?> returnType, @Nullable ScriptFunction function) {
        // (Throwable, int)V: abandons, the throwable deciding whether the counts are dirty.
        var abandoning = MethodHandles.insertArguments(ABANDON, ABANDON_FUNCTION_ARGUMENT, function)
                .bindTo(state);
        // (Throwable, int)R: rethrows the throwable.
        var rethrow =
                MethodHandles.dropArguments(MethodHandles.throwException(returnType, Throwable.class), 1, int.class);
        return MethodHandles.foldArguments(rethrow, abandoning);
    }

    /// Returns the cleanup of [MethodHandles#tryFinally], which runs however the entry ends: it counts the entry as
    /// left, delivers the changes of watched values if the entry was the outermost (milestone 9 design 3.3),
    /// with the throwable leaving it, if any, to which a listener's exception is then added as suppressed, so that
    /// delivery never replaces a trap; and passes the result on, `(Throwable)V` for a `void` entry,
    /// `(Throwable, R)R` otherwise.
    private static MethodHandle exitCleanup(HostEntryState state, Class<?> returnType) {
        // (Throwable)V: exits, the throwable `null` if the entry returned.
        var exit = (state.meter() == null ? EXIT : EXIT_METERED).bindTo(state);
        if (returnType == void.class) {
            return exit;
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
                        Runnable.class,
                        wrap(findInitializer(loader, moduleName), state, EntryPoint.initializer(moduleName)))
                .run();
    }

    private static MethodHandle findInitializer(ScriptClassLoader loader, String moduleName) {
        try {
            // Initialised now, which runs nothing since a module class has no static initialiser, so that the handles
            // of its methods carry no initialisation barrier, which their first call would replace by allocating.
            var moduleClass = Class.forName(ModuleClassEmitter.classNameOf(moduleName), true, loader);
            return MethodHandles.lookup()
                    .findStatic(moduleClass, ScriptStacks.INITIALIZER_METHOD_NAME, MethodType.methodType(void.class));
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("generated module class is not loadable: " + moduleName, exception);
        }
    }
}
