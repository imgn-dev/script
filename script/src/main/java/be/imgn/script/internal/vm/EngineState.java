package be.imgn.script.internal.vm;

/// What an engine shares with every VM created from it (design 1.1): its settings, its global definitions, and its
/// cache of compiled snippets (design 6.5). Thread-safe.
public final class EngineState {

    private final int snippetCacheCapacity;
    private final EngineDefinitions definitions;
    private final EngineSnippetCache snippetCache;

    /// Creates the state of an engine.
    ///
    /// @param snippetCacheCapacity how many snippets the engine's cache, and each VM's cache, keep; positive
    /// @param definitions the constants and host functions every VM of the engine starts with
    public EngineState(int snippetCacheCapacity, EngineDefinitions definitions) {
        this.snippetCacheCapacity = snippetCacheCapacity;
        this.definitions = definitions;
        this.snippetCache = new EngineSnippetCache(snippetCacheCapacity);
    }

    /// Creates the state of an engine without definitions.
    public EngineState(int snippetCacheCapacity) {
        this(snippetCacheCapacity, EngineDefinitions.NONE);
    }

    /// Returns how many snippets the engine's cache, and each VM's cache, keep.
    public int snippetCacheCapacity() {
        return snippetCacheCapacity;
    }

    /// Returns the constants and host functions every VM of the engine starts with.
    public EngineDefinitions definitions() {
        return definitions;
    }

    /// Returns the engine's cache of compiled snippets.
    public EngineSnippetCache snippetCache() {
        return snippetCache;
    }
}
