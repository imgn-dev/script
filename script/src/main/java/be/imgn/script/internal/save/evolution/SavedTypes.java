package be.imgn.script.internal.save.evolution;

import be.imgn.script.internal.save.SaveFormat;
import be.imgn.script.internal.save.SavedType;
import java.util.List;

/// The variants of a saved sum type, `Option` or `Result` (milestone 7 design 4.4), as the language names them:
/// `Some(T) | None`, `Ok(T) | Err(E)`, a positional field by its position.
final class SavedTypes {

    private static final String POSITIONAL = "0";

    private SavedTypes() {}

    /// Returns how many variants `type`, a saved sum type, `Option` or `Result`, has.
    static int variantCount(SavedType type) {
        return type instanceof SavedType.Sum sum ? sum.variants().size() : 2;
    }

    /// Returns the name of variant `variant` of `type`.
    static String variantName(SavedType type, int variant) {
        return switch (type) {
            case SavedType.Sum sum -> sum.variants().get(variant).name();
            case SavedType.Option _ -> variant == 0 ? "Some" : "None";
            default -> variant == 0 ? "Ok" : "Err";
        };
    }

    /// Returns the field types of variant `variant` of `type`, in order.
    static List<Integer> variantFieldTypes(SavedType type, int variant) {
        return switch (type) {
            case SavedType.Sum sum ->
                sum.variants().get(variant).fields().stream()
                        .map(SavedType.Field::type)
                        .toList();
            case SavedType.Option(var value) -> variant == 0 ? List.of(value) : List.of();
            case SavedType.Result(var value, var error) -> List.of(variant == 0 ? value : error);
            default -> throw new IllegalArgumentException("not a sum type: " + type);
        };
    }

    /// Returns the name of field `field` of variant `variant` of `type`: its own for a named variant, its position
    /// otherwise.
    static String variantFieldName(SavedType type, int variant, int field) {
        if (type instanceof SavedType.Sum sum) {
            var variantEntry = sum.variants().get(variant);
            var name = variantEntry.form() == SaveFormat.VARIANT_NAMED
                    ? variantEntry.fields().get(field).name()
                    : null;
            return name == null ? Integer.toString(field) : name;
        }
        return POSITIONAL;
    }

    /// Returns whether `type` is a sum type, an `Option` or a `Result`.
    static boolean hasVariants(SavedType type) {
        return type instanceof SavedType.Sum || type instanceof SavedType.Option || type instanceof SavedType.Result;
    }

    /// Returns whether `type` is a named type: a struct, a sum type or a Java class.
    static boolean isNamed(SavedType type) {
        return type instanceof SavedType.Struct || type instanceof SavedType.Sum || type instanceof SavedType.JavaClass;
    }

    /// Returns the qualified name of `type`, a struct, a sum type or a Java class.
    static String nameOf(SavedType type) {
        return switch (type) {
            case SavedType.Struct struct -> struct.name();
            case SavedType.Sum sum -> sum.name();
            case SavedType.JavaClass javaClass -> javaClass.name();
            default -> throw new IllegalArgumentException("not a named type: " + type);
        };
    }
}
