package be.imgn.script.internal.layout;

import java.util.List;

/// Where one variant of a sum type keeps its fields in the sum type's layout (milestone 4 design 7.1).
///
/// @param name the variant's name: a declared variant, or `Some`, `None`, `Ok` or `Err`
/// @param tag its tag, the value of the layout's first scalar when a value is this variant
/// @param slots for each scalar of the variant's own fields, in their order, the index of the scalar of the sum
///     type's layout that holds it
public record VariantLayout(String name, int tag, List<Integer> slots) {

    public VariantLayout {
        slots = List.copyOf(slots);
    }
}
