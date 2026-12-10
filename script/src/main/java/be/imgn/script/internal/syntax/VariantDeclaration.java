package be.imgn.script.internal.syntax;

import java.util.List;

/// A variant of an `enum` declaration (milestone 4 design 2.1): `Hit { damage: i32 }`, `Heal(i32)` or `Miss`.
///
/// @param name the variant's name
/// @param nameSpan where its name is written
/// @param form how it declares its fields
/// @param fields its fields in declaration order, without defaults; a positional field is named by its position
///     (`0`, `1`, ...) and its name's span is its type's; none for a unit variant
public record VariantDeclaration(String name, SourceSpan nameSpan, VariantForm form, List<FieldDeclaration> fields) {

    public VariantDeclaration {
        fields = List.copyOf(fields);
    }
}
