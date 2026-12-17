package be.imgn.script;

import java.util.HashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// The host's descriptions of what an engine declares outside the global definitions, which [VmDefinitions] lists:
/// its events, declared classes and their members, structs and mapped enums. The descriptions of host functions,
/// constants, variables and host arrays belong to their definitions instead, since a VM defines those too. Never
/// part of compilation, never saved. Immutable once built; [Builder] is not thread-safe.
final class EngineDescriptions {

    /// The descriptions of an engine that has none.
    static final EngineDescriptions NONE = new Builder().build();

    private final Map<String, String> events;
    private final Map<Class<?>, String> classes;
    private final Map<Class<?>, Map<String, String>> members;
    private final Map<String, String> structs;
    private final Map<String, String> enums;

    private EngineDescriptions(Builder builder) {
        this.events = Map.copyOf(builder.events);
        this.classes = Map.copyOf(builder.classes);
        var membersCopy = new HashMap<Class<?>, Map<String, String>>();
        builder.members.forEach((type, descriptions) -> membersCopy.put(type, Map.copyOf(descriptions)));
        this.members = Map.copyOf(membersCopy);
        this.structs = Map.copyOf(builder.structDescriptions());
        this.enums = Map.copyOf(builder.enums);
    }

    /// Returns the description of the event `path`, or `null`.
    @Nullable
    String event(String path) {
        return events.get(path);
    }

    /// Returns the description of the declared class `type`, or `null`.
    @Nullable
    String javaClass(Class<?> type) {
        return classes.get(type);
    }

    /// Returns the description the declaration of `type` gives the members named `name`, or `null`.
    @Nullable
    String member(Class<?> type, String name) {
        var descriptions = members.get(type);
        return descriptions == null ? null : descriptions.get(name);
    }

    /// Returns the description of the struct `name`, or `null`.
    @Nullable
    String struct(String name) {
        return structs.get(name);
    }

    /// Returns the description of the mapped script enum `name` (`monsters.Element`), or `null`.
    @Nullable
    String mappedEnum(String name) {
        return enums.get(name);
    }

    /// Collects the descriptions of an engine being built; a later description of a thing replaces an earlier one,
    /// except for a struct, whose declaration's description wins over those of the records mapped to it.
    static final class Builder {

        private final Map<String, String> events = new HashMap<>();
        private final Map<Class<?>, String> classes = new HashMap<>();
        private final Map<Class<?>, Map<String, String>> members = new HashMap<>();
        private final Map<String, String> structs = new HashMap<>();
        private final Map<String, String> declaredStructs = new HashMap<>();
        private final Map<String, String> enums = new HashMap<>();

        void event(String path, String text) {
            events.put(path, text);
        }

        void javaClass(Class<?> type, @Nullable String text, Map<String, String> memberDescriptions) {
            if (text != null) {
                classes.put(type, text);
            }
            if (!memberDescriptions.isEmpty()) {
                members.put(type, memberDescriptions);
            }
        }

        void declaredStruct(String name, String text) {
            declaredStructs.put(name, text);
        }

        void mappedRecord(String structName, String text) {
            structs.putIfAbsent(structName, text);
        }

        void mappedEnum(String name, String text) {
            enums.put(name, text);
        }

        EngineDescriptions build() {
            return new EngineDescriptions(this);
        }

        private Map<String, String> structDescriptions() {
            var all = new HashMap<>(structs);
            all.putAll(declaredStructs);
            return all;
        }
    }
}
