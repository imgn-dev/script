package be.imgn.script.internal.patterns;

import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.semantics.BuiltinVariants;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.Type;
import java.util.ArrayList;
import java.util.List;

/// Resolves [Occurrence]s to the scalars of the scrutinee's layout (milestone 4 design 7.1) that hold their values.
public final class Occurrences {

    private Occurrences() {}

    /// Returns the indices, in the layout of `scrutinee`, of the scalars that hold the value at `occurrence`, in the
    /// order of that value's own layout.
    ///
    /// @throws IllegalArgumentException if a step of `occurrence` does not fit the type it steps into
    public static List<Integer> scalars(Layouts layouts, Type scrutinee, Occurrence occurrence) {
        var type = scrutinee;
        var scalars = allScalarsOf(layouts, type);
        for (var step : occurrence.path()) {
            switch (step) {
                case Occurrence.StructField(var index) -> {
                    scalars = structFieldScalars(layouts, type, index, scalars);
                    type = fieldTypeOf(type, index);
                }
                case Occurrence.VariantField(var tag, var index) -> {
                    scalars = variantFieldScalars(layouts, type, tag, index, scalars);
                    type = BuiltinVariants.fieldsOf(type, tag).get(index).type();
                }
            }
        }
        return List.copyOf(scalars);
    }

    private static List<Integer> allScalarsOf(Layouts layouts, Type type) {
        var count = layouts.layoutOf(type).scalarCount();
        var scalars = new ArrayList<Integer>(count);
        for (var index = 0; index < count; index++) {
            scalars.add(index);
        }
        return scalars;
    }

    /// Returns the scalars of field `index` of `type`, a struct whose scalars are `scalars`: its fields' scalars
    /// follow each other in declaration order.
    private static List<Integer> structFieldScalars(Layouts layouts, Type type, int index, List<Integer> scalars) {
        var offset = 0;
        for (var before = 0; before < index; before++) {
            offset += layouts.layoutOf(fieldTypeOf(type, before)).scalarCount();
        }
        var count = layouts.layoutOf(fieldTypeOf(type, index)).scalarCount();
        return scalars.subList(offset, offset + count);
    }

    /// Returns the scalars of field `index` of the variant of tag `tag` of `type`, whose scalars are `scalars`: the
    /// pool slots that the variant keeps the field in.
    private static List<Integer> variantFieldScalars(
            Layouts layouts, Type type, int tag, int index, List<Integer> scalars) {
        var fieldScalars = new ArrayList<Integer>();
        for (var slot : layouts.fieldSlots(type, tag, index)) {
            fieldScalars.add(scalars.get(slot));
        }
        return fieldScalars;
    }

    private static Type fieldTypeOf(Type type, int index) {
        if (!(type instanceof StructType(var symbol))) {
            throw new IllegalArgumentException("not a struct: " + type.displayName());
        }
        return symbol.fields().get(index).type();
    }
}
