package be.imgn.script.internal.runtime;

import be.imgn.script.PrintSink;
import be.imgn.script.ScriptTrap;
import be.imgn.script.internal.codegen.ModuleClassEmitter;
import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.runtime.support.VmServices;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/// The internal state of one VM: its services, and the modules installed in it with their class loaders.
///
/// `be.imgn.script.Vm` delegates to it; the script test runner uses it directly, so that tests install modules
/// through exactly the code a host uses.
///
/// Before the first VM is created, the runtime is warmed up ([RuntimeWarmUp]), so that no class is first initialised
/// deep in a script's recursion (design 4).
public final class VmRuntime {

    private static final MethodHandle CALL_DEPTH_TRAP;

    static {
        RuntimeWarmUp.run();
        try {
            CALL_DEPTH_TRAP = MethodHandles.lookup()
                    .findStatic(
                            CallDepth.class, "trap", MethodType.methodType(ScriptTrap.class, StackOverflowError.class));
        } catch (ReflectiveOperationException exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }

    private final VmServices services;
    private final Map<String, ScriptClassLoader> loadersByModuleName = new LinkedHashMap<>();

    public VmRuntime(PrintSink printSink) {
        this.services = new VmServices(printSink);
    }

    public boolean isInstalled(String moduleName) {
        return loadersByModuleName.containsKey(moduleName);
    }

    /// Installs a compiled module and runs its initialiser. Installation is all or nothing (DESIGN.md 5.2):
    /// the module counts as installed only once its initialiser has returned, so after a trap the same name
    /// can be loaded again.
    ///
    /// @throws be.imgn.script.ScriptTrap if the initialiser traps
    public void install(CompilationResult compiled) {
        if (compiled.hasErrors()) {
            throw new IllegalArgumentException("cannot install a module that has errors: " + compiled.moduleName());
        }
        var loader = ModuleInstaller.defineUnit(compiled, List.of(services));
        ModuleInstaller.runInitializer(loader, compiled.moduleName());
        loadersByModuleName.put(compiled.moduleName(), loader);
    }

    /// Returns a handle on an exported function of an installed module, for Java tests and the benchmark (design 10);
    /// milestone 2 builds the host's typed entry points on it. A stack overflow in the call becomes a
    /// [be.imgn.script.TrapKind#CALL_DEPTH_EXCEEDED] trap.
    ///
    /// @param type the function's JVM type: `int`, `float`, `boolean` and `String` for `i32`, `f32`, `bool` and
    ///     `string`, and `void` for a function without a return type
    /// @throws IllegalArgumentException if the module is not installed, or has no exported function of that
    ///     name and type
    public MethodHandle exportedFunction(String moduleName, String functionName, MethodType type) {
        var loader = loadersByModuleName.get(moduleName);
        if (loader == null) {
            throw new IllegalArgumentException("no module named '" + moduleName + "' is installed");
        }
        if (functionName.startsWith(ScriptStacks.INITIALIZER_METHOD_NAME)) {
            throw new IllegalArgumentException("the module initialiser is not a function");
        }
        MethodHandle function;
        try {
            var moduleClass = loader.loadClass(ModuleClassEmitter.classNameOf(moduleName));
            // A public lookup finds only public methods: those of exported functions, and the initialiser, excluded
            // above.
            function = MethodHandles.publicLookup().findStatic(moduleClass, functionName, type);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalArgumentException(
                    "module '" + moduleName + "' has no exported function '" + functionName + "' of type " + type,
                    exception);
        }
        var trap = MethodHandles.filterReturnValue(
                CALL_DEPTH_TRAP, MethodHandles.throwException(type.returnType(), ScriptTrap.class));
        var handler = MethodHandles.dropArguments(trap, 1, type.parameterList());
        return MethodHandles.catchException(function, StackOverflowError.class, handler);
    }

    /// Returns the class loaders of the installed units; for tests.
    List<ScriptClassLoader> unitLoaders() {
        return List.copyOf(loadersByModuleName.values());
    }
}
