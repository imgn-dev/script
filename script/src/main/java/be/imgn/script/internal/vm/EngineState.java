package be.imgn.script.internal.vm;

import be.imgn.script.internal.java.JavaClasses;

/// What an engine shares with every VM created from it (design 1.1): its settings, its global definitions, the Java
/// classes it declares, and its cache of compiled snippets (design 6.5). Thread-safe.
public final class EngineState {

    private final int snippetCacheCapacity;
    private final EngineDefinitions definitions;
    private final JavaClasses javaClasses;
    private final EngineSnippetCache snippetCache;

    /// Creates the state of an engine.
    ///
    /// @param snippetCacheCapacity how many snippets the engine's cache, and each VM's cache, keep; positive
    /// @param definitions the constants, host functions and classes every VM of the engine starts with
    /// @param javaClasses the Java classes the engine declares, with their members
    public EngineState(int snippetCacheCapacity, EngineDefinitions definitions, JavaClasses javaClasses) {
        this.snippetCacheCapacity = snippetCacheCapacity;
        this.definitions = definitions;
        this.javaClasses = javaClasses;
        this.snippetCache = new EngineSnippetCache(snippetCacheCapacity);
    }

    /// Creates the state of an engine without definitions.
    public EngineState(int snippetCacheCapacity) {
        this(snippetCacheCapacity, EngineDefinitions.NONE, JavaClasses.EMPTY);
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
}
