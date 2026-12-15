package be.imgn.script.internal.vm;

import be.imgn.script.internal.compiler.CompilerSettings;
import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.save.SaveConfiguration;
import java.lang.invoke.MethodHandle;
import java.util.HashMap;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/// What an engine shares with every VM created from it (design 1.1): its settings, the internal settings of its
/// compilations, its global definitions, the Java classes it declares, its cache of compiled snippets (design
/// 6.5), the adapters of its host functional interfaces (milestone 6 design 5.2), and the raisers of its events
/// (milestone 6 design 9.5), and what saving its VMs needs (milestone 7 design 8). Thread-safe.
public final class EngineState {

    private final int snippetCacheCapacity;
    private final EngineDefinitions definitions;
    private final JavaClasses javaClasses;
    private final EngineSnippetCache snippetCache;
    private final CompilerSettings compilerSettings;

    /// The adapter of each host functional interface a unit of one of the engine's VMs converted a function value
    /// to (milestone 6 design 5.2), generated once for the engine. Guarded by `this`, the engine's lock.
    private final Map<Class<?>, MethodHandle> adapters = new HashMap<>();

    /// The raiser of each event the engine declares (milestone 6 design 9.5), by path: a method of its event
    /// bridge unit, `(EventRegistry, P...)V`, which a VM binds to its registry of the event. Looked up only.
    private final Map<String, MethodHandle> eventRaisers;

    private final SaveConfiguration saveConfiguration;

    /// Where the engine passes the bytes of each adapter unit it generates, by unit name, for the digest of the
    /// test suite's classes; `null` for none.
    private final @Nullable BiConsumer<String, byte[]> unitSink;

    /// Creates the state of an engine.
    ///
    /// @param snippetCacheCapacity how many snippets the engine's cache, and each VM's cache, keep; positive
    /// @param definitions the constants, host functions and classes every VM of the engine starts with
    /// @param javaClasses the Java classes the engine declares, with their members
    /// @param compilerSettings the settings of every compilation of the engine: its modules, snippets and
    ///     background compilations
    /// @param eventRaisers the raiser of each event the engine declares, by path (milestone 6 design 9.5)
    public EngineState(
            int snippetCacheCapacity,
            EngineDefinitions definitions,
            JavaClasses javaClasses,
            CompilerSettings compilerSettings,
            Map<String, MethodHandle> eventRaisers) {
        this(
                snippetCacheCapacity,
                definitions,
                javaClasses,
                compilerSettings,
                eventRaisers,
                SaveConfiguration.NONE,
                null);
    }

    /// Creates the state of an engine.
    ///
    /// @param snippetCacheCapacity how many snippets the engine's cache, and each VM's cache, keep; positive
    /// @param definitions the constants, host functions and classes every VM of the engine starts with
    /// @param javaClasses the Java classes the engine declares, with their members
    /// @param compilerSettings the settings of every compilation of the engine: its modules, snippets and
    ///     background compilations
    /// @param eventRaisers the raiser of each event the engine declares, by path (milestone 6 design 9.5)
    /// @param saveConfiguration its codecs and the host arrays it opts into saves (milestone 7 design 8)
    /// @param unitSink where the engine passes the bytes of each adapter unit it generates, by unit name; `null`
    ///     for none
    public EngineState(
            int snippetCacheCapacity,
            EngineDefinitions definitions,
            JavaClasses javaClasses,
            CompilerSettings compilerSettings,
            Map<String, MethodHandle> eventRaisers,
            SaveConfiguration saveConfiguration,
            @Nullable BiConsumer<String, byte[]> unitSink) {
        this.saveConfiguration = saveConfiguration;
        this.unitSink = unitSink;
        this.snippetCacheCapacity = snippetCacheCapacity;
        this.definitions = definitions;
        this.javaClasses = javaClasses;
        this.snippetCache = new EngineSnippetCache(snippetCacheCapacity);
        this.compilerSettings = compilerSettings;
        this.eventRaisers = Map.copyOf(eventRaisers);
    }

    /// Creates the state of an engine without definitions, with the production settings.
    public EngineState(int snippetCacheCapacity) {
        this(snippetCacheCapacity, EngineDefinitions.NONE, JavaClasses.EMPTY, CompilerSettings.PRODUCTION, Map.of());
    }

    /// Returns how many snippets the engine's cache, and each VM's cache, keep.
    public int snippetCacheCapacity() {
        return snippetCacheCapacity;
    }

    /// Returns the constants, host functions and classes every VM of the engine starts with.
    public EngineDefinitions definitions() {
        return definitions;
    }

    /// Returns the Java classes the engine declares, with their members.
    public JavaClasses javaClasses() {
        return javaClasses;
    }

    /// Returns the engine's cache of compiled snippets.
    public EngineSnippetCache snippetCache() {
        return snippetCache;
    }

    /// Returns the settings of every compilation of the engine.
    public CompilerSettings compilerSettings() {
        return compilerSettings;
    }

    /// Returns its codecs and the host arrays it opts into saves (milestone 7 design 8).
    public SaveConfiguration saveConfiguration() {
        return saveConfiguration;
    }

    /// Passes `classBytes`, the class of the engine's unit `unitName`, to the sink of the test suite's digest, if
    /// the engine has one.
    public void captureUnit(String unitName, byte[] classBytes) {
        if (unitSink != null) {
            unitSink.accept(unitName, classBytes);
        }
    }

    /// Returns the raiser of the event `path` (milestone 6 design 9.5), `(EventRegistry, P...)V`.
    ///
    /// @throws IllegalStateException if the engine declares no event `path`
    public MethodHandle eventRaiser(String path) {
        var raiser = eventRaisers.get(path);
        if (raiser == null) {
            throw new IllegalStateException("the engine declares no event '" + path + "'");
        }
        return raiser;
    }

    /// Returns the adapter of the host functional interface `functionalInterface` (milestone 6 design 5.2): the one
    /// the engine has, or the one `generator` generates for it, under the engine's lock, the first time a unit of
    /// one of its VMs needs it.
    public synchronized MethodHandle adapterOf(
            Class<?> functionalInterface, Function<Class<?>, MethodHandle> generator) {
        return adapters.computeIfAbsent(functionalInterface, generator);
    }
}
