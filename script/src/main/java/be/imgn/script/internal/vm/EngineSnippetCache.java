package be.imgn.script.internal.vm;

import be.imgn.script.internal.compiler.CompilationResult;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/// An engine's cache of compiled snippets (milestone 2 design 6.5), shared by every VM of the engine and by
/// `Engine.compileSnippet`. Thread-safe.
///
/// It holds only what compilation produced (class bytes, linkage list, dependencies and warnings), never a VM's
/// objects, so an entry is valid for a VM when each of its dependencies has the same signature there, or, for a
/// module's publication, the same fingerprint (milestone 6 design 6.8). Different VMs may give a name different
/// types, so a key keeps up to [#MAXIMUM_VARIANTS] variants, the oldest replaced first. Beyond its capacity,
/// the least recently used keys are dropped.
public final class EngineSnippetCache {

    /// The most variants a key keeps.
    static final int MAXIMUM_VARIANTS = 4;

    /// The default initial capacity and load factor of a `HashMap`, which a `LinkedHashMap` in access order must state.
    private static final int INITIAL_CAPACITY = 16;

    private static final float LOAD_FACTOR = 0.75f;

    private final Map<SnippetKey, List<CompilationResult>> variantsByKey;

    /// Creates a cache that keeps at most `capacity` keys.
    public EngineSnippetCache(int capacity) {
        this.variantsByKey = new LinkedHashMap<>(INITIAL_CAPACITY, LOAD_FACTOR, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<SnippetKey, List<CompilationResult>> eldest) {
                return size() > capacity;
            }
        };
    }

    /// Returns the variant of `key` whose dependencies all have their compiled signatures in `definitions`, if there
    /// is one, and marks the key as used.
    public synchronized Optional<CompilationResult> lookup(SnippetKey key, GlobalScope definitions) {
        var variants = variantsByKey.get(key);
        if (variants == null) {
            return Optional.empty();
        }
        return variants.stream()
                .filter(variant -> isCurrent(variant.dependencies(), definitions))
                .findFirst();
    }

    /// Stores `compiled`, a snippet compiled without errors, as a variant of `key`: it replaces a variant with the same
    /// dependencies, or else the oldest one when the key has [#MAXIMUM_VARIANTS] already.
    public synchronized void store(SnippetKey key, CompilationResult compiled) {
        var variants = variantsByKey.computeIfAbsent(key, _ -> new ArrayList<>());
        variants.removeIf(variant -> variant.dependencies().equals(compiled.dependencies()));
        variants.add(compiled);
        if (variants.size() > MAXIMUM_VARIANTS) {
            variants.removeFirst();
        }
    }

    /// Returns the number of variants of `key`; for tests.
    synchronized int variantCount(SnippetKey key) {
        var variants = variantsByKey.get(key);
        return variants == null ? 0 : variants.size();
    }

    /// Returns the keys, least recently used first; for tests.
    synchronized List<SnippetKey> keys() {
        return List.copyOf(variantsByKey.keySet());
    }

    /// Returns whether each of `dependencies` has a definition with its signature in `definitions` (design
    /// 7.3), or, for a module's publication, a publication with its fingerprint (milestone 6 design 6.8).
    public static boolean isCurrent(List<Dependency> dependencies, GlobalScope definitions) {
        for (var dependency : dependencies) {
            var publication = dependency.publication();
            if (publication != null) {
                if (PublicationUses.differenceFrom(publication, definitions, "snippet") != null) {
                    return false;
                }
                continue;
            }
            var current = definitions.lookup(dependency.path());
            if (current == null || !current.signature().equals(dependency.signature())) {
                return false;
            }
        }
        return true;
    }
}
