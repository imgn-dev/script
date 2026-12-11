package be.imgn.script.internal.vm;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// The events an engine declares (milestone 6 design 9.1), in their own namespace, reached through `events`:
/// each path is an event or a namespace of events, never both. Fixed when the engine is built, shared by every
/// VM of the engine, immutable and thread-safe.
public final class EngineEvents {

    /// The events of an engine that declares none.
    public static final EngineEvents NONE = new EngineEvents(Map.of(), Set.of());

    /// The events by path, in declaration order.
    private final Map<String, EventSignature> events;

    /// The namespaces the paths imply. Only looked up, never iterated.
    private final Set<String> namespaces;

    /// Creates the events `events`, by path in declaration order, whose paths imply `namespaces`.
    private EngineEvents(Map<String, EventSignature> events, Set<String> namespaces) {
        this.events = Collections.unmodifiableMap(events);
        this.namespaces = Set.copyOf(namespaces);
    }

    /// Returns the event `path`, or `null` if the engine declares none.
    public @Nullable EventSignature lookup(String path) {
        return events.get(path);
    }

    /// Returns whether `path` is a namespace of events: a proper prefix of an event's path, such as `player`
    /// when `player.enteredArea` is declared.
    public boolean isNamespace(String path) {
        return namespaces.contains(path);
    }

    /// Returns every event, in declaration order.
    public List<EventSignature> all() {
        return List.copyOf(events.values());
    }

    /// Collects the events of an engine being built: their paths first, as they are declared, so that a path
    /// that conflicts with another is refused at once, then their signatures, once the engine's Java classes
    /// are known. Not thread-safe.
    static final class Builder {

        /// The declared paths, in declaration order.
        private final List<String> paths = new ArrayList<>();

        /// The declared paths and the namespaces they imply, only looked up.
        private final Set<String> declared = new HashSet<>();
        private final Set<String> namespaces = new HashSet<>();

        /// Reserves `path` for an event.
        ///
        /// @throws IllegalStateException if `path` is declared already, is a namespace of events, or extends an
        ///     event's path
        void declare(String path) {
            if (declared.contains(path)) {
                throw new IllegalStateException("the event '" + path + "' is already declared by this engine builder");
            }
            if (namespaces.contains(path)) {
                throw new IllegalStateException(
                        "cannot declare the event '" + path + "': it is a namespace of other events");
            }
            var prefixes = GlobalPaths.namespacesOf(path);
            for (var prefix : prefixes) {
                if (declared.contains(prefix)) {
                    throw new IllegalStateException("cannot declare the event '" + path + "': '" + prefix
                            + "' is an event, so it cannot be a namespace");
                }
            }
            paths.add(path);
            declared.add(path);
            namespaces.addAll(prefixes);
        }

        /// Returns the events of `signatures`, one per declared path in declaration order.
        EngineEvents build(List<EventSignature> signatures) {
            var events = new LinkedHashMap<String, EventSignature>();
            for (var signature : signatures) {
                events.put(signature.path(), signature);
            }
            return new EngineEvents(events, namespaces);
        }
    }
}
