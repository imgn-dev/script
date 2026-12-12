package be.imgn.script.internal.vm;

import be.imgn.script.internal.semantics.ArrayType;
import be.imgn.script.internal.semantics.FieldSymbol;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.semantics.ListType;
import be.imgn.script.internal.semantics.MapType;
import be.imgn.script.internal.semantics.OptionType;
import be.imgn.script.internal.semantics.ResultType;
import be.imgn.script.internal.semantics.StructSymbol;
import be.imgn.script.internal.semantics.SumTypeSymbol;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.semantics.TypeSymbol;
import be.imgn.script.internal.semantics.VariantSymbol;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/// The layout of a struct or sum type of a module as an interface fingerprint records it (milestone 6 design
/// 6.5): what an importer's code depends on of the type, whether or not it names it. A struct's fields in
/// order, each with its type and its default, which importers fold into their constructions; a sum type's
/// variants in order, each as it is declared, which tells its form and its fields. Types are written with their
/// module (`a.Damage`), so that a field of a same-named type of another module differs.
///
/// A deep layout fingerprint ([DeepLayoutFingerprint]) records the same parts without the defaults, which are
/// not layout.
///
/// @param name the type's name with its module, as `a.Damage`
/// @param parts one text per field of a struct (`field amount: i32 = 3`) or per variant of a sum type
///     (`variant Hit { amount: i32 }`, `variant Heal(i32)`, `variant Miss`), in declaration order
public record TypeFingerprint(String name, List<String> parts) {

    public TypeFingerprint {
        parts = List.copyOf(parts);
    }

    /// Returns the layout of `symbol`, each field written by `fieldText`: `amount: i32`, with or without its
    /// default. Types are named as the module compiling on this thread names them, so callers run it outside
    /// every module.
    public static TypeFingerprint of(TypeSymbol symbol, Function<FieldSymbol, String> fieldText) {
        var parts = new ArrayList<String>();
        switch (symbol) {
            case StructSymbol struct -> {
                for (var field : struct.fields()) {
                    parts.add("field " + fieldText.apply(field));
                }
            }
            case SumTypeSymbol sum -> {
                for (var variant : sum.variants()) {
                    parts.add("variant " + variantText(variant, fieldText));
                }
            }
        }
        return new TypeFingerprint(symbol.type().displayName(), parts);
    }

    /// Returns the types of the fields of `symbol`: a struct's in order, or each variant's in order, the
    /// variants in tag order.
    public static List<Type> fieldTypesOf(TypeSymbol symbol) {
        var fieldTypes = new ArrayList<Type>();
        switch (symbol) {
            case StructSymbol struct -> {
                for (var field : struct.fields()) {
                    fieldTypes.add(field.type());
                }
            }
            case SumTypeSymbol sum -> {
                for (var variant : sum.variants()) {
                    for (var field : variant.fields()) {
                        fieldTypes.add(field.type());
                    }
                }
            }
        }
        return fieldTypes;
    }

    /// Returns the types `type` is built from besides its fields: the payloads of an `Option` or a `Result`,
    /// the elements, keys and values of a collection, the parameters and result of a function type. A nullable
    /// type's base is never a type of a module.
    public static List<Type> typeArgumentsOf(Type type) {
        return switch (type) {
            case OptionType(var valueType) -> List.of(valueType);
            case ResultType(var valueType, var errorType) -> List.of(valueType, errorType);
            case ListType(var elementType) -> List.of(elementType);
            case ArrayType(var elementType) -> List.of(elementType);
            case MapType(var keyType, var valueType) -> List.of(keyType, valueType);
            case FunctionType(var parameterTypes, var resultType) -> {
                var types = new ArrayList<>(parameterTypes);
                types.add(resultType);
                yield types;
            }
            default -> List.of();
        };
    }

    /// Returns `variant` as it is declared, its form told by its punctuation: `Hit { amount: i32 }`,
    /// `Hit(i32)` or `Miss`, a named field written by `fieldText`.
    private static String variantText(VariantSymbol variant, Function<FieldSymbol, String> fieldText) {
        var fields = new ArrayList<String>();
        for (var field : variant.fields()) {
            fields.add(
                    switch (variant.form()) {
                        case NAMED -> fieldText.apply(field);
                        case POSITIONAL, UNIT -> field.type().displayName();
                    });
        }
        return switch (variant.form()) {
            case NAMED -> variant.name() + " { " + String.join(", ", fields) + " }";
            case POSITIONAL -> variant.name() + "(" + String.join(", ", fields) + ")";
            case UNIT -> variant.name();
        };
    }
}
