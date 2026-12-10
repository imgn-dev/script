package be.imgn.script.internal.runtime;

import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.runtime.support.ReturnRegisters;
import be.imgn.script.internal.vm.DefinitionRecord;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodType;
import java.util.List;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/// A snippet installed in a VM (milestone 2 design 6.4, 6.6): its unit's class loader, a handle on its method, and the
/// definitions it linked against. It is valid while each of those definitions is current; the VM's snippet cache and
/// the slots of the handles that target it are all that keep it alive. Used on its VM's thread only.
final class InstalledSnippet {

    private static final MethodType BOXED_RESULT_TYPE = MethodType.methodType(Object.class);

    private final CompilationResult compiled;
    private final ScriptClassLoader loader;
    private final MethodHandle method;
    private final List<DefinitionRecord> records;
    private final ReturnRegisters registers;
    private @Nullable Supplier<?> evaluator;

    /// Creates the installation of a snippet.
    ///
    /// @param compiled what compiling the snippet produced
    /// @param loader the class loader of its unit
    /// @param method its static method `$snippet`, of type `()R`, `R` the JVM type of its result
    /// @param records the definition of each of its dependencies when it was installed, constants included (plan
    ///     amendment 18)
    /// @param registers the return registers of the VM it is installed in, which its host entry clears
    InstalledSnippet(
            CompilationResult compiled,
            ScriptClassLoader loader,
            MethodHandle method,
            List<DefinitionRecord> records,
            ReturnRegisters registers) {
        this.compiled = compiled;
        this.loader = loader;
        this.method = method;
        this.records = List.copyOf(records);
        this.registers = registers;
    }

    /// Returns what compiling the snippet produced.
    CompilationResult compiled() {
        return compiled;
    }

    /// Returns the class loader of the snippet's unit.
    ScriptClassLoader loader() {
        return loader;
    }

    /// Returns the snippet's static method `$snippet`, of type `()R`, `R` the JVM type of its result.
    MethodHandle method() {
        return method;
    }

    /// Returns the definition of each of the snippet's dependencies when it was installed.
    List<DefinitionRecord> records() {
        return records;
    }

    /// Returns the entry through which `evaluate` runs this snippet: a host entry whose result is boxed (`null`
    /// without a value). Built at the first evaluation and kept, so that evaluating a cached text creates no
    /// adapter and no proxy. It calls this installation only, and the VM's cache never returns an installation
    /// whose definitions are no longer current, so a stale snippet is never evaluated through it.
    Supplier<?> evaluator() {
        var current = evaluator;
        if (current == null) {
            // asType boxes the result, and turns no value into null. A proxy calls the handle without the engine's
            // Java code catching Throwable, as invoking it directly would require.
            var call = HostEntry.wrap(method, registers).asType(BOXED_RESULT_TYPE);
            current = MethodHandleProxies.asInterfaceInstance(Supplier.class, call);
            evaluator = current;
        }
        return current;
    }
}
