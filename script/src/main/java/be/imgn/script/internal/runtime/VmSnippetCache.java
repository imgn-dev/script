package be.imgn.script.internal.runtime;

import be.imgn.script.internal.vm.GlobalState;
import be.imgn.script.internal.vm.SnippetKey;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/// A VM's cache of installed snippets (milestone 2 design 6.5): beyond its capacity, the least recently used ones are
/// dropped, and their units can then be unloaded once no handle targets them (design 6.6). Used on the VM's thread
/// only.
final class VmSnippetCache {

    /// The default initial capacity and load factor of a `HashMap`, which a `LinkedHashMap` in access order must state.
    private static final int INITIAL_CAPACITY = 16;

    private static final float LOAD_FACTOR = 0.75f;

    private final Map<SnippetKey, InstalledSnippet> snippets;

    VmSnippetCache(int capacity) {
        this.snippets = new LinkedHashMap<>(INITIAL_CAPACITY, LOAD_FACTOR, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<SnippetKey, InstalledSnippet> eldest) {
                return size() > capacity;
            }
        };
    }

    /// Returns the installed snippet of `key` if it is still valid in `globals` (design 6.4), and marks it as used;
    /// an invalid one is dropped.
    Optional<InstalledSnippet> lookup(SnippetKey key, GlobalState globals) {
        var installed = snippets.get(key);
        if (installed == null) {
            return Optional.empty();
        }
        if (!globals.areCurrent(installed.records())) {
            snippets.remove(key);
            return Optional.empty();
        }
        return Optional.of(installed);
    }

    void store(SnippetKey key, InstalledSnippet installed) {
        snippets.put(key, installed);
    }

    /// Returns the keys, least recently used first; for tests.
    List<SnippetKey> keys() {
        return List.copyOf(snippets.keySet());
    }

    /// Returns the class loaders of the cached snippets; for tests.
    List<ScriptClassLoader> loaders() {
        return snippets.values().stream().map(InstalledSnippet::loader).toList();
    }
}
