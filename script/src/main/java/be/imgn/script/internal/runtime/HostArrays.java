package be.imgn.script.internal.runtime;

import be.imgn.script.HostColumn;
import be.imgn.script.ScriptType;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.layout.ColumnLayout;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.runtime.support.ColumnShape;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.vm.Signature.HostArraySignature;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;

/// The engine side of host arrays (milestone 5 design 6.1): the checks of a declaration's element type, and the
/// columns of a host array of that type, which every VM of the engine binds.
public final class HostArrays {

    /// The rule of the element types of host arrays, for messages.
    private static final String ELEMENT_RULE = "a host array's elements are i32, i64, f32 or bool, or records "
            + "declared or mapped as structs whose components are, at any depth, int, long, float, boolean or such "
            + "records, none nullable";

    /// The name of the only column of a host array of a scalar element type.
    private static final String SCALAR_COLUMN_NAME = "value";

    /// The separator of the parts of a scalar's path in a layout, which a column's name writes as `.`.
    private static final char LAYOUT_PATH_SEPARATOR = '$';

    private static final char COLUMN_PATH_SEPARATOR = '.';

    /// The array class of each column code a host array's columns can have.
    private static final Map<Character, Class<?>> ARRAY_CLASSES = Map.of(
            ColumnShape.BOOL_CODE, boolean[].class,
            ColumnShape.INT_CODE, int[].class,
            ColumnShape.LONG_CODE, long[].class,
            ColumnShape.FLOAT_CODE, float[].class);

    private HostArrays() {}

    /// Checks that `elementType` can be the element type of a host array when a builder declares it, before its
    /// records' structs exist: [ScriptType#I32], [ScriptType#I64], [ScriptType#F32], [ScriptType#BOOL], or the type
    /// of a record that `isStructRecord` accepts, not nullable. [#signatureOf] checks the record's components once
    /// they are known.
    ///
    /// @throws IllegalArgumentException if it cannot be
    public static void checkDeclaredType(String name, ScriptType elementType, Predicate<Class<?>> isStructRecord) {
        var javaClass = ApiAccess.factory().javaClassOf(elementType);
        var scalar = elementType.equals(ScriptType.I32)
                || elementType.equals(ScriptType.I64)
                || elementType.equals(ScriptType.F32)
                || elementType.equals(ScriptType.BOOL);
        var structRecord = javaClass != null && !elementType.isNullable() && isStructRecord.test(javaClass);
        if (!scalar && !structRecord) {
            throw new IllegalArgumentException("host array '" + name + "' cannot have elements of type '"
                    + elementType.name() + "': " + ELEMENT_RULE);
        }
    }

    /// Returns the signature of the host array `name` of elements of `elementType`, on an engine whose classes and
    /// records are `classes`, after checking each component of a record element type at any depth.
    ///
    /// @throws IllegalArgumentException naming the component if one cannot be in a host array: one of another type
    ///     than `int`, `long`, `float`, `boolean` or a record of the same kind, a nullable record (which would be
    ///     an `Option` with a tag), or a record without components
    public static HostArraySignature signatureOf(String name, ScriptType elementType, JavaClasses classes) {
        var type = HostTypes.toType(elementType, classes);
        if (!(type instanceof StructType struct)) {
            return new HostArraySignature(name, type, null);
        }
        checkComponents(name, struct);
        var javaClass =
                Objects.requireNonNull(ApiAccess.factory().javaClassOf(elementType), "the class of a struct token");
        return new HostArraySignature(name, type, javaClass.asSubclass(Record.class));
    }

    /// Checks the fields of `struct`, at any depth, with a work list of the structs to check and the path of
    /// fields that reached each.
    private static void checkComponents(String name, StructType struct) {
        var pending = new ArrayDeque<Reached>();
        pending.push(new Reached(struct, ""));
        while (!pending.isEmpty()) {
            var reached = pending.pop();
            var fields = reached.struct().symbol().fields();
            if (fields.isEmpty()) {
                throw refused(
                        name,
                        reached.path(),
                        "the struct '" + reached.struct().displayName() + "', whose record has no components");
            }
            for (var field : fields) {
                var path =
                        reached.path().isEmpty() ? field.name() : reached.path() + COLUMN_PATH_SEPARATOR + field.name();
                if (field.type() instanceof StructType nested) {
                    pending.push(new Reached(nested, path));
                } else if (!isColumnType(field.type())) {
                    throw refused(name, path, "of type '" + field.type().displayName() + "'");
                }
            }
        }
    }

    private static boolean isColumnType(Type type) {
        return type == BuiltinType.I32
                || type == BuiltinType.I64
                || type == BuiltinType.F32
                || type == BuiltinType.BOOL;
    }

    private static IllegalArgumentException refused(String name, String path, String what) {
        var component = path.isEmpty() ? "its element" : "its component '" + path + "'";
        return new IllegalArgumentException("host array '" + name + "' cannot hold its element type: " + component
                + " is " + what + "; " + ELEMENT_RULE);
    }

    /// Returns the columns of a host array of signature `signature`: the shape descriptor of its storage, and each
    /// column's name and array class, in column order (design 6.1).
    public static HostArrayLayout layoutOf(HostArraySignature signature) {
        var layouts = new Layouts();
        var elementType = signature.elementType();
        var columnLayout = ColumnLayout.of(elementType, layouts);
        var scalars = layouts.layoutOf(elementType).scalars();
        var columns = new ArrayList<HostColumn>();
        for (var index = 0; index < scalars.size(); index++) {
            var path = scalars.get(index).path();
            var columnName =
                    path.isEmpty() ? SCALAR_COLUMN_NAME : path.replace(LAYOUT_PATH_SEPARATOR, COLUMN_PATH_SEPARATOR);
            var arrayClass = ARRAY_CLASSES.get(columnLayout.columns().get(index).code());
            if (arrayClass == null) {
                throw new IllegalStateException("a host array column of the code "
                        + columnLayout.columns().get(index).code());
            }
            columns.add(new HostColumn(columnName, arrayClass));
        }
        return new HostArrayLayout(columnLayout.descriptor(), columns);
    }

    /// The columns of a host array.
    ///
    /// @param descriptor the shape descriptor of its storage (milestone 5 design 8.4)
    /// @param columns its columns, in column order
    public record HostArrayLayout(String descriptor, List<HostColumn> columns) {

        public HostArrayLayout {
            columns = List.copyOf(columns);
        }
    }

    /// A struct reached by the check of a host array's element type, and the path of fields that reached it.
    private record Reached(StructType struct, String path) {}
}
