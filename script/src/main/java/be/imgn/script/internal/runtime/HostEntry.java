package be.imgn.script.internal.runtime;

import be.imgn.script.ScriptTrap;
import be.imgn.script.internal.codegen.ModuleClassEmitter;
import be.imgn.script.internal.runtime.support.ReturnRegisters;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/// The one way the host enters script code (design 5.3): a module initialiser, an exported function called from
/// Java (a typed entry point or a boxed call), a snippet handle and an evaluation. A host entry turns a
/// [StackOverflowError] raised by script code into a [be.imgn.script.TrapKind#CALL_DEPTH_EXCEEDED] trap; a
/// [ScriptTrap] passes through unchanged. Whatever leaves it by an exception, it first clears the reference registers
/// of its VM's [ReturnRegisters] (milestone 4 design 7.4): a stack overflow can strike between a function's register
/// writes and its caller's reads, and must not leave a host object reachable through them.
///
/// It is built from method handle combinators, so that no Java code catches the error: the handlers run once the
/// stack has unwound to the entry.
final class HostEntry {

    private static final MethodHandle CALL_DEPTH_TRAP;

    private static final MethodHandle CLEAR_REFERENCES;

    static {
        try {
            var lookup = MethodHandles.lookup();
            CALL_DEPTH_TRAP = lookup.findStatic(
                    CallDepth.class, "trap", MethodType.methodType(ScriptTrap.class, StackOverflowError.class));
            CLEAR_REFERENCES =
                    lookup.findVirtual(ReturnRegisters.class, "clearReferences", MethodType.methodType(void.class));
        } catch (ReflectiveOperationException exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }

    private HostEntry() {}

    /// Returns `target` wrapped as a host entry into the VM whose return registers are `registers`: of the same type,
    /// it throws the `call depth exceeded` trap where `target` throws a [StackOverflowError], and clears the
    /// reference registers before any throwable leaves it.
    static MethodHandle wrap(MethodHandle target, ReturnRegisters registers) {
        var type = target.type();
        var trap = MethodHandles.filterReturnValue(
                CALL_DEPTH_TRAP, MethodHandles.throwException(type.returnType(), ScriptTrap.class));
        var overflowHandler = MethodHandles.dropArguments(trap, 1, type.parameterList());
        var trapping = MethodHandles.catchException(target, StackOverflowError.class, overflowHandler);
        // (Throwable)V: clears the registers, ignoring the throwable.
        var clearing = MethodHandles.dropArguments(CLEAR_REFERENCES.bindTo(registers), 0, Throwable.class);
        // (Throwable)R: clears the registers, then rethrows the throwable.
        var clearThenRethrow =
                MethodHandles.foldArguments(MethodHandles.throwException(type.returnType(), Throwable.class), clearing);
        var throwableHandler = MethodHandles.dropArguments(clearThenRethrow, 1, type.parameterList());
        return MethodHandles.catchException(trapping, Throwable.class, throwableHandler);
    }

    /// Runs the module initialiser of the unit defined by `loader` through a host entry into the VM whose return
    /// registers are `registers`.
    ///
    /// @throws ScriptTrap if the initialiser traps
    static void runInitializer(ScriptClassLoader loader, String moduleName, ReturnRegisters registers) {
        // A Runnable proxy lets the initialiser run without the engine's Java code catching Throwable, as invoking a
        // MethodHandle directly would require. A ScriptTrap propagates unchanged.
        MethodHandleProxies.asInterfaceInstance(Runnable.class, wrap(findInitializer(loader, moduleName), registers))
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
