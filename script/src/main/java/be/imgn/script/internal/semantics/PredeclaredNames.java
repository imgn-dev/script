package be.imgn.script.internal.semantics;

import java.util.Map;
import org.jspecify.annotations.Nullable;

/// The names the language predeclares (design 2): built-in types, functions, namespaces and variants. A script cannot
/// declare any of them, even those whose feature comes in a later milestone, so that no later milestone changes what
/// a script's name means.
public final class PredeclaredNames {

    private static final Map<String, PredeclaredName> NAMES = Map.ofEntries(
            available("i32", NameKind.TYPE),
            available("f32", NameKind.TYPE),
            available("bool", NameKind.TYPE),
            available("string", NameKind.TYPE),
            available("print", NameKind.FUNCTION),
            available("vec2", NameKind.TYPE),
            available("vec3", NameKind.TYPE),
            available("vec4", NameKind.TYPE),
            available("quat", NameKind.TYPE),
            available("Option", NameKind.TYPE),
            available("Result", NameKind.TYPE),
            available("Array", NameKind.TYPE),
            available("List", NameKind.TYPE),
            available("Map", NameKind.TYPE),
            available("Subscription", NameKind.TYPE),
            later("Coroutine", NameKind.TYPE),
            available("math", NameKind.NAMESPACE),
            available("random", NameKind.NAMESPACE),
            available("events", NameKind.NAMESPACE),
            available("Some", NameKind.VARIANT),
            available("None", NameKind.VARIANT),
            available("Ok", NameKind.VARIANT),
            available("Err", NameKind.VARIANT));

    private PredeclaredNames() {}

    /// Returns the predeclared name `name`, or `null` if the language does not predeclare it.
    static @Nullable PredeclaredName lookup(String name) {
        return NAMES.get(name);
    }

    /// Returns whether the language predeclares `name`, which then cannot be the first segment of a global path either
    /// (design 3.1).
    public static boolean isPredeclared(String name) {
        return NAMES.containsKey(name);
    }

    private static Map.Entry<String, PredeclaredName> available(String name, NameKind kind) {
        return Map.entry(name, new PredeclaredName(name, kind, true));
    }

    private static Map.Entry<String, PredeclaredName> later(String name, NameKind kind) {
        return Map.entry(name, new PredeclaredName(name, kind, false));
    }

    /// What a predeclared name is.
    enum NameKind {
        TYPE("a type"),
        FUNCTION("a function"),
        NAMESPACE("a namespace"),
        VARIANT("a variant");

        private final String description;

        NameKind(String description) {
            this.description = description;
        }

        /// Returns how diagnostics describe a name of this kind: `a type`, `a namespace`.
        String description() {
            return description;
        }
    }

    /// A predeclared name.
    ///
    /// @param name the name
    /// @param kind what it is
    /// @param available whether this milestone supports it; using a name whose feature comes later is an error
    record PredeclaredName(String name, NameKind kind, boolean available) {}
}
