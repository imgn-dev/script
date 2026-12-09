package be.imgn.script.benchmarks;

import be.imgn.script.Source;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.runtime.VmRuntime;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodType;

/// Loads the scripts of the benchmarks and exposes their exported functions as Java interfaces.
final class Scripts {

    private Scripts() {}

    /// Compiles and installs `text` as the module `moduleName` in a new runtime, and returns its exported function
    /// `functionName` as an instance of `type`, a functional interface whose method has the function's signature.
    static <T> T exportedFunction(String moduleName, String text, String functionName, Class<T> type) {
        var compiled = Compiler.compile(Source.of(moduleName + ".script", text), moduleName);
        if (compiled.hasErrors()) {
            throw new IllegalStateException("the benchmark script does not compile: " + compiled.diagnostics());
        }
        var runtime = new VmRuntime(_ -> {});
        runtime.install(compiled);
        var method = type.getMethods()[0];
        var signature = MethodType.methodType(method.getReturnType(), method.getParameterTypes());
        return MethodHandleProxies.asInterfaceInstance(
                type, runtime.exportedFunction(moduleName, functionName, signature));
    }
}
