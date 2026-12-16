package be.imgn.script.internal.inspect;

import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.Type;
import java.util.List;

/// A value a watch names inside a variable by struct field names (milestone 9 design 3.1): its type, and the slots
/// of its scalars among the variable's, in its layout's order. A sum type, an `Option`, a `Result` or a collection
/// ends a path: the value holding a field inside one is watched whole.
public final class FieldPath {

    private final Type type;
    private final int[] slots;

    private FieldPath(Type type, int[] slots) {
        this.type = type;
        this.slots = slots;
    }

    /// Returns the value at the struct field names `fields`, outermost first, inside a variable of type
    /// `variableType`, whose layouts `layouts` computes; the variable itself when `fields` is empty.
    ///
    /// @throws IllegalArgumentException if a name is not a field of the struct the path reached, or follows a value
    ///     that is not a struct, naming it
    public static FieldPath resolve(Type variableType, List<String> fields, Layouts layouts) {
        var type = variableType;
        var offset = 0;
        for (var name : fields) {
            if (!(type instanceof StructType struct)) {
                throw new IllegalArgumentException(
                        "a value of type " + type.displayName() + " has no field '" + name + "' to watch");
            }
            var field = struct.symbol().field(name);
            if (field == null) {
                throw new IllegalArgumentException("struct " + struct.displayName() + " has no field '" + name + "'");
            }
            for (var earlier : struct.symbol().fields()) {
                if (earlier.name().equals(name)) {
                    break;
                }
                offset += layouts.layoutOf(earlier.type()).scalarCount();
            }
            type = field.type();
        }
        var slots = new int[layouts.layoutOf(type).scalarCount()];
        for (var index = 0; index < slots.length; index++) {
            slots[index] = offset + index;
        }
        return new FieldPath(type, slots);
    }

    /// Returns the type of the value.
    public Type type() {
        return type;
    }

    /// Returns the slots of the value's scalars among the variable's.
    public int[] slots() {
        return slots;
    }
}
