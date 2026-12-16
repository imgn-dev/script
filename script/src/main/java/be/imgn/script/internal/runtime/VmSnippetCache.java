package be.imgn.script.internal.runtime;

import be.imgn.script.internal.semantics.ExpectedResult;
import be.imgn.script.internal.vm.GlobalState;
import be.imgn.script.internal.vm.SnippetKey;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/// A VM's cache of installed snippets (milestone 2 design 6.5): beyond its capacity, the least recently used ones are
/// dropped, and their units can then be unloaded once no handle targets them (design 6.6); the snippets compiled in a
/// module's scope are dropped as soon as an installation they link ends (milestone 9 design 5.2). Used on the VM's
/// thread only.
///
/// A snippet of the global scope with no stated type, which `vm.evaluate` runs, is keyed by its text alone, and every
/// other one by its [SnippetKey]: a text never equals a key, and so a cached evaluation finds its snippet without
/// making a key (milestone 9 design 9, P4), in the same map, under the same capacity.
final class VmSnippetCache {

    /// The default initial capacity and load factor of a `HashMap`, which a `LinkedHashMap` in access order must state.
    private static final int INITIAL_CAPACITY = 16;

    private static final float LOAD_FACTOR = 0.75f;

    /// The snippets, by their text or their [SnippetKey] ([#cacheKey(SnippetKey)]).
    private final Map<Object, InstalledSnippet> snippets;

    VmSnippetCache(int capacity) {
        this.snippets = new LinkedHashMap<>(INITIAL_CAPACITY, LOAD_FACTOR, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Object, InstalledSnippet> eldest) {
                return size() > capacity;
            }
        };
    }

    /// Returns the installed snippet of `key` if it is still valid in `globals` (design 6.4), and marks it as used;
    /// an invalid one is dropped.
    Optional<InstalledSnippet> lookup(SnippetKey key, GlobalState globals) {
        return Optional.ofNullable(lookupValid(cacheKey(key), globals));
    }

    /// Returns the installed snippet `text` of the global scope with no stated type, as [#lookup(SnippetKey,
    /// GlobalState)] does, or `null`: without allocating, for `vm.evaluate`.
    @Nullable
    InstalledSnippet lookupUntyped(String text, GlobalState globals) {
        return lookupValid(text, globals);
    }

    private @Nullable InstalledSnippet lookupValid(Object cacheKey, GlobalState globals) {
        var installed = snippets.get(cacheKey);
        if (installed == null) {
            return null;
        }
        if (!globals.areCurrent(installed.records())) {
            snippets.remove(cacheKey);
            return null;
        }
        return installed;
    }

    void store(SnippetKey key, InstalledSnippet installed) {
        snippets.put(cacheKey(key), installed);
    }

    /// Drops every snippet compiled in a module's scope that links the installation of the module `moduleName`, which
    /// ends (milestone 9 design 5.2): one in its scope, or one that links it through an import, so that no dropped
    /// installation's loader stays reachable until the snippet is evicted.
    void purgeModule(String moduleName) {
        snippets.entrySet()
                .removeIf(entry -> entry.getKey() instanceof SnippetKey key
                        && key.module() != null
                        && (moduleName.equals(key.module())
                                || entry.getValue().compiled().linkedModules().contains(moduleName)));
    }

    /// Returns the keys, least recently used first; for tests.
    List<SnippetKey> keys() {
        return snippets.keySet().stream().map(VmSnippetCache::snippetKey).toList();
    }

    /// Returns the class loaders of the cached snippets; for tests.
    List<ScriptClassLoader> loaders() {
        return snippets.values().stream().map(InstalledSnippet::loader).toList();
    }

    /// Returns what `key` is cached under: its text for a snippet of the global scope with no stated type, `key`
    /// itself otherwise.
    private static Object cacheKey(SnippetKey key) {
        return key.module() == null && ExpectedResult.ANY.equals(key.expected()) ? key.text() : key;
    }

    /// Returns the [SnippetKey] of what [#cacheKey(SnippetKey)] returned.
    private static SnippetKey snippetKey(Object cacheKey) {
        return cacheKey instanceof String text ? new SnippetKey(text, ExpectedResult.ANY) : (SnippetKey) cacheKey;
    }
}
