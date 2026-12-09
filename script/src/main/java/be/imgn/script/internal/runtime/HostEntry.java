package be.imgn.script.internal.runtime;

import be.imgn.script.ScriptTrap;
import be.imgn.script.internal.codegen.ModuleClassEmitter;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/// The one way the host enters script code (design 5.3): a module initialiser, an exported function called from
/// Java (a typed entry point or a boxed call), a snippet handle and an evaluation. A host entry turns a
/// [StackOverflowError] raised by script code into a [be.imgn.script.TrapKind#CALL_DEPTH_EXCEEDED] trap; a
/// [ScriptTrap] passes through unchanged.
///
/// It is built from method handle combinators, so that no Java code catches the error: the handler runs once the
/// stack has unwound to the entry.
final class HostEntry {

    private static final MethodHandle CALL_DEPTH_TRAP;

    static {
        try {
            CALL_DEPTH_TRAP = MethodHandles.lookup()
                    .findStatic(
                            CallDepth.class, "trap", MethodType.methodType(ScriptTrap.class, StackOverflowError.class));
        } catch (ReflectiveOperationException exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }

    private HostEntry() {}

    /// Returns `target` wrapped as a host entry: of the same type, it throws the `call depth exceeded` trap where
    /// `target` throws a [StackOverflowError].
    static MethodHandle wrap(MethodHandle target) {
        var type = target.type();
        var trap = MethodHandles.filterReturnValue(
                CALL_DEPTH_TRAP, MethodHandles.throwException(type.returnType(), ScriptTrap.class));
        var handler = MethodHandles.dropArguments(trap, 1, type.parameterList());
        return MethodHandles.catchException(target, StackOverflowError.class, handler);
    }

    /// Runs the module initialiser of the unit defined by `loader` through a host entry.
    ///
    /// @throws ScriptTrap if the initialiser traps
    static void runInitializer(ScriptClassLoader loader, String moduleName) {
        // A Runnable proxy lets the initialiser run without the engine's Java code catching Throwable, as invoking a
        // MethodHandle directly would require. A ScriptTrap propagates unchanged.
        MethodHandleProxies.asInterfaceInstance(Runnable.class, wrap(findInitializer(loader, moduleName)))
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
