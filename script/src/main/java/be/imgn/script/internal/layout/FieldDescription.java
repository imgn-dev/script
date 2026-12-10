package be.imgn.script.internal.layout;

import java.util.List;

/// Where a field keeps its value in a recorded layout (milestone 4 design 7.1).
///
/// @param name the field's name; `0`, `1`, ... for the fields of a positional variant
/// @param slots the indices of the scalars of the type's layout that hold the field's scalars, in their order: one
///     for a scalar field, several for a field of a compound type
public record FieldDescription(String name, List<Integer> slots) {

    public FieldDescription {
        slots = List.copyOf(slots);
    }
}
