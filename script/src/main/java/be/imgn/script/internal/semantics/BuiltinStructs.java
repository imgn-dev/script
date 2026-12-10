package be.imgn.script.internal.semantics;

import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayList;
import java.util.List;

/// The built-in structs `vec2`, `vec3`, `vec4` and `quat` (milestone 4 design 6.1): structs of `f32` fields `x`,
/// `y`, `z`, `w`, in that order, as many as the type has. Their names are predeclared types of every module and
/// snippet, so that one `vec3` is the same type everywhere. They have no methods and no operator definitions: the
/// operations of design 6.1 are built in ([VectorOperators]), and so is their text form, `vec3(1.0, 2.0, 3.0)`.
public final class BuiltinStructs {

    /// The two-component vector.
    public static final StructSymbol VEC2 = create("vec2", 2);

    /// The three-component vector.
    public static final StructSymbol VEC3 = create("vec3", 3);

    /// The four-component vector.
    public static final StructSymbol VEC4 = create("vec4", 4);

    /// The quaternion.
    public static final StructSymbol QUAT = create("quat", 4);

    /// The built-in structs, in the order the language reference lists them.
    private static final List<StructSymbol> ALL = List.of(VEC2, VEC3, VEC4, QUAT);

    private BuiltinStructs() {}

    /// Returns the built-in structs.
    static List<StructSymbol> all() {
        return ALL;
    }

    /// Returns whether `type` is the type of a built-in struct.
    public static boolean isBuiltin(Type type) {
        return type instanceof StructType(var symbol) && ALL.contains(symbol);
    }

    /// Returns whether `type` is `vec2`, `vec3` or `vec4`: a vector, which the component-wise operations of design
    /// 6.1 take, unlike `quat`.
    static boolean isVector(Type type) {
        return type instanceof StructType(var symbol) && symbol != QUAT && ALL.contains(symbol);
    }

    /// Returns the struct `name` of `size` fields, named `x`, `y`, `z`, `w` in that order.
    private static StructSymbol create(String name, int size) {
        // No script writes these declarations, so their spans are empty. The values are local: a static field
        // declared after the public constants would not be initialised yet when these are made.
        var notDeclared = SourceSpan.emptyAt(0);
        var fieldNames = List.of("x", "y", "z", "w");
        var struct = new StructSymbol(name, new TypeOrigin.BuiltInOrigin(), notDeclared);
        var fields = new ArrayList<FieldSymbol>();
        for (var index = 0; index < size; index++) {
            fields.add(new FieldSymbol(fieldNames.get(index), BuiltinType.F32, notDeclared));
        }
        struct.defineFields(fields);
        struct.defineMethods(List.of());
        struct.defineOperators(List.of());
        return struct;
    }
}
