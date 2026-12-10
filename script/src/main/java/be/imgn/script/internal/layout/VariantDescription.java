package be.imgn.script.internal.layout;

import java.util.List;

/// A variant of a sum type in a recorded layout (milestone 4 design 7.1).
///
/// @param name the variant's name
/// @param tag its tag, the value of the layout's first scalar when a value is this variant
/// @param fields where its fields are kept, in declaration order; none for a unit variant
public record VariantDescription(String name, int tag, List<FieldDescription> fields) {

    public VariantDescription {
        fields = List.copyOf(fields);
    }
}
