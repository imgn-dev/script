package be.imgn.script.internal.semantics;

import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// The names the language predeclares (design 2): built-in types, functions, namespaces and variants. A script cannot
/// declare any of them.
public final class PredeclaredNames {

    /// The namespace of the VM's random generator, which an engine without the built-in generator does not have.
    static final String RANDOM = "random";

    private static final Map<String, PredeclaredName> NAMES = Map.ofEntries(
            predeclared("i32", NameKind.TYPE),
            predeclared("i64", NameKind.TYPE),
            predeclared("f32", NameKind.TYPE),
            predeclared("bool", NameKind.TYPE),
            predeclared("string", NameKind.TYPE),
            predeclared("print", NameKind.FUNCTION),
            predeclared("vec2", NameKind.TYPE),
            predeclared("vec3", NameKind.TYPE),
            predeclared("vec4", NameKind.TYPE),
            predeclared("quat", NameKind.TYPE),
            predeclared("Option", NameKind.TYPE),
            predeclared("Result", NameKind.TYPE),
            predeclared("Array", NameKind.TYPE),
            predeclared("List", NameKind.TYPE),
            predeclared("Map", NameKind.TYPE),
            predeclared("Subscription", NameKind.TYPE),
            predeclared("Coroutine", NameKind.TYPE),
            predeclared("math", NameKind.NAMESPACE),
            predeclared(RANDOM, NameKind.NAMESPACE),
            predeclared("events", NameKind.NAMESPACE),
            predeclared("Some", NameKind.VARIANT),
            predeclared("None", NameKind.VARIANT),
            predeclared("Ok", NameKind.VARIANT),
            predeclared("Err", NameKind.VARIANT));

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

    /// Returns how an editor writes the type of `name`: its own name for a type or a namespace; for `print` and the
    /// variants, whose types depend on their use, a type with the placeholders `T` and `E`.
    static String editorTypeOf(PredeclaredName name) {
        return switch (name.name()) {
            case "print" -> "fn(T)";
            case "Some", "None" -> "Option<T>";
            case "Ok", "Err" -> "Result<T, E>";
            default -> name.name();
        };
    }

    /// Returns the names of the predeclared namespaces scripts can use, sorted: `events`, `math`, and `random` when
    /// the engine has the built-in generator.
    public static List<String> namespaces(boolean builtInRandom) {
        return NAMES.values().stream()
                .filter(name -> name.kind() == NameKind.NAMESPACE)
                .map(PredeclaredName::name)
                .filter(name -> builtInRandom || !name.equals(RANDOM))
                .sorted()
                .toList();
    }

    /// Returns every predeclared name.
    static List<PredeclaredName> names() {
        return List.copyOf(NAMES.values());
    }

    private static Map.Entry<String, PredeclaredName> predeclared(String name, NameKind kind) {
        return Map.entry(name, new PredeclaredName(name, kind));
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
    record PredeclaredName(String name, NameKind kind) {}
}
