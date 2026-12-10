package be.imgn.script.internal.semantics;

import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.VariantForm;
import java.util.List;

/// A variant of a sum type (milestone 4 design 2.1).
///
/// @param name the variant's name
/// @param tag its index in declaration order, which is its tag at run time (design 7.1)
/// @param form how it declares its fields
/// @param fields its fields in declaration order; those of a positional variant are named `0`, `1`, ...; none for a
///     unit variant
/// @param span the span of its declaration
public record VariantSymbol(String name, int tag, VariantForm form, List<FieldSymbol> fields, SourceSpan span) {

    public VariantSymbol {
        fields = List.copyOf(fields);
    }
}
