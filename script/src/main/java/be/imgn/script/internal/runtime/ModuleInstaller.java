package be.imgn.script.internal.runtime;

import be.imgn.script.internal.codegen.ModuleClassEmitter;
import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.runtime.support.Linkage;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.List;

/// Defines a compiled unit in its own class loader and runs its module initialiser (DESIGN.md 5.3).
final class ModuleInstaller {

    private static final Module ENGINE_MODULE = ModuleInstaller.class.getModule();
    private static final String SUPPORT_PACKAGE = Linkage.class.getPackageName();

    private ModuleInstaller() {}

    /// Creates the unit's loader, gives its unnamed module access to the runtime library, and defines its classes.
    static ScriptClassLoader defineUnit(CompilationResult compiled, List<Object> linkageTable) {
        var loader = new ScriptClassLoader(compiled.moduleName(), linkageTable, CompilerRuntime.loadableClasses());
        var unitModule = loader.getUnnamedModule();
        // The support package stays unexported; only this unit's code may use it. On the class path both calls are
        // no-ops, since everything is in unnamed modules.
        ENGINE_MODULE.addExports(SUPPORT_PACKAGE, unitModule);
        // The engine looks up the unit's methods, so its module must read the unit's module.
        ENGINE_MODULE.addReads(unitModule);
        for (var generatedClass : compiled.classes()) {
            loader.define(generatedClass.binaryName(), generatedClass.classBytes());
        }
        return loader;
    }

    /// Runs the module initialiser of the unit defined by `loader`; a stack overflow in it becomes a trap.
    ///
    /// @throws be.imgn.script.ScriptTrap if the initialiser traps
    static void runInitializer(ScriptClassLoader loader, String moduleName) {
        var initializer = findInitializer(loader, moduleName);
        // A Runnable proxy lets the initialiser run without the engine's Java code catching Throwable, as invoking a
        // MethodHandle directly would require. A ScriptTrap propagates unchanged.
        var runnable = MethodHandleProxies.asInterfaceInstance(Runnable.class, initializer);
        try {
            runnable.run();
        } catch (StackOverflowError overflow) {
            throw CallDepth.trap(overflow);
        }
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
