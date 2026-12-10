package be.imgn.script.internal.runtime;

import be.imgn.script.internal.codegen.SnippetClassEmitter;
import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.runtime.support.ReturnRegisters;
import be.imgn.script.internal.semantics.ExpectedResult;
import be.imgn.script.internal.vm.EngineState;
import be.imgn.script.internal.vm.GlobalState;
import be.imgn.script.internal.vm.SnippetKey;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.util.List;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/// The snippets of one VM (milestone 2 design 6): its cache of installed snippets, their installation, and the two
/// ways the host runs them, handles and `evaluate`. Used on the VM's thread only.
///
/// A snippet is looked up in the VM's cache, then in the engine's (installing the bytes), and compiled against the
/// VM's live definitions only when both miss (design 6.5).
public final class VmSnippets {

    private final EngineState engineState;
    private final GlobalState globals;
    private final ReturnRegisters registers;
    private final VmSnippetCache cache;
    private final Function<CompilationResult, ScriptClassLoader> unitDefiner;

    /// Creates the snippets of a VM whose definitions are `globals` and whose return registers are `registers`, which
    /// defines a compiled unit, with its linkage resolved in the VM, with `unitDefiner`.
    VmSnippets(
            EngineState engineState,
            GlobalState globals,
            ReturnRegisters registers,
            Function<CompilationResult, ScriptClassLoader> unitDefiner) {
        this.engineState = engineState;
        this.globals = globals;
        this.registers = registers;
        this.cache = new VmSnippetCache(engineState.snippetCacheCapacity());
        this.unitDefiner = unitDefiner;
    }

    /// Returns a handle on the snippet `text`: an instance of `functionalInterface`, whose method returns what
    /// `expected` states (checked by the caller with [SnippetInterfaces]).
    ///
    /// @throws be.imgn.script.CompilationException if the snippet has compile errors
    public <F> F handle(String text, ExpectedResult expected, Class<F> functionalInterface) {
        var key = new SnippetKey(text, expected);
        return handleOn(key, installed(key), functionalInterface);
    }

    /// Returns a handle on `compiled`, the snippet `key` compiled by this VM's engine, after installing it: an
    /// instance of `functionalInterface`, whose method returns what `key` expects.
    ///
    /// @throws be.imgn.script.DefinitionsChangedException if a definition the snippet uses changed since it was
    ///     compiled (design 7.3)
    public <F> F handle(SnippetKey key, CompilationResult compiled, Class<F> functionalInterface) {
        globals.validate(compiled.dependencies(), "snippet");
        var installed = cache.lookup(key, globals).orElse(null);
        if (installed == null) {
            installed = install(compiled);
            cache.store(key, installed);
        }
        return handleOn(key, installed, functionalInterface);
    }

    /// Runs the snippet `text` with no stated type and returns its result, boxed, or `null` without a value.
    ///
    /// @throws be.imgn.script.CompilationException if the snippet has compile errors
    /// @throws be.imgn.script.ScriptTrap if the snippet traps
    public @Nullable Object evaluate(String text) {
        return installed(new SnippetKey(text, ExpectedResult.ANY)).evaluator().get();
    }

    /// Installs `compiled`, a snippet compiled without errors against this VM's live definitions, without the caches,
    /// runs it, and returns its result, boxed, or `null` without a value: for the script test suite, which compiles
    /// snippets with its own source names (milestone 2 design 12.2).
    ///
    /// @throws be.imgn.script.ScriptTrap if the snippet traps
    public @Nullable Object run(CompilationResult compiled) {
        globals.validate(compiled.dependencies(), "snippet");
        return install(compiled).evaluator().get();
    }

    GlobalState globals() {
        return globals;
    }

    /// Returns a valid installation of the snippet `key`: from the VM's cache, or installed from the engine's cache
    /// or a new compilation, and then stored in the VM's cache.
    ///
    /// @throws be.imgn.script.CompilationException if the snippet must be compiled and has compile errors
    InstalledSnippet installed(SnippetKey key) {
        var cached = cache.lookup(key, globals);
        if (cached.isPresent()) {
            return cached.get();
        }
        var installed = install(SnippetCompiler.compile(engineState.snippetCache(), key, globals.scope()));
        cache.store(key, installed);
        return installed;
    }

    /// Returns the class loaders of the snippets in the VM's cache; for tests.
    List<ScriptClassLoader> cachedLoaders() {
        return cache.loaders();
    }

    /// Returns the keys of the VM's cache, least recently used first; for tests.
    List<SnippetKey> cachedKeys() {
        return cache.keys();
    }

    /// Creates the slot of a handle on the snippet `key`, targeting `installed`; for tests.
    SnippetSlot newSlot(SnippetKey key, InstalledSnippet installed) {
        return new SnippetSlot(this, key, installed);
    }

    private <F> F handleOn(SnippetKey key, InstalledSnippet installed, Class<F> functionalInterface) {
        var slot = newSlot(key, installed);
        return MethodHandleProxies.asInterfaceInstance(functionalInterface, HostEntry.wrap(slot.invoker(), registers));
    }

    /// Installs a snippet validated against the current definitions: defines its unit, and records the definitions it
    /// links against.
    private InstalledSnippet install(CompilationResult compiled) {
        var records = globals.currentRecords(compiled.dependencies());
        var loader = unitDefiner.apply(compiled);
        return new InstalledSnippet(compiled, loader, findMethod(loader), records, registers);
    }

    private static MethodHandle findMethod(ScriptClassLoader loader) {
        try {
            // Initialised now rather than at the first call, which a host function may make deep in a script's
            // recursion (milestone 2 design 10.2).
            var snippetClass = Class.forName(SnippetClassEmitter.CLASS_NAME, true, loader);
            var method = snippetClass.getMethod(ScriptStacks.SNIPPET_METHOD_NAME);
            return MethodHandles.publicLookup().unreflect(method);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("generated snippet class is not loadable", exception);
        }
    }
}
