package be.imgn.script.internal.layout;

import be.imgn.script.internal.runtime.support.ColumnShape;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.CompilingModule;
import be.imgn.script.internal.semantics.MapType;
import be.imgn.script.internal.semantics.OptionType;
import be.imgn.script.internal.semantics.ResultType;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.SumType;
import be.imgn.script.internal.semantics.Type;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// The columns of a collection whose elements are of a given type (milestone 5 design 4.1): one per scalar of the
/// element's layout, in layout order, each of the kind its scalar needs, numbered within its kind; and the shape
/// descriptor (design 8.4) through which an installation builds the runtime's `ColumnShape`.
///
/// The descriptor is the column codes in layout order, a `/`, the element's logical layout, a `/`, and the element
/// type's display name: the same element type always gives the same string, so the same source gives the same class
/// bytes. The logical layout is empty for a scalar type; for a struct it lists each field with the column numbers of
/// its scalars, in layout order (`{hp:0;position:1,2,3}`); for a sum type, an `Option` or a `Result`, each variant
/// with its tag and fields (`[Some#0{0:1}|None#1{}]`).
///
/// A map's entries (milestone 5 design 4.4) have the key's columns, then the value's, numbered within their kinds
/// across both: the descriptor writes a `:` between the key's codes and the value's, and its logical layout is the
/// key's, a `=`, and the value's ([#ofMap(MapType, Layouts)]).
///
/// @param columns the columns, in layout order
/// @param keyColumns for a map's entries, the number of the key's columns, which come first; [#NO_KEY] otherwise
/// @param logicalLayout the element's logical layout, as the descriptor writes it
/// @param displayName the element type's display name
public record ColumnLayout(List<Column> columns, int keyColumns, String logicalLayout, String displayName) {

    /// The [#keyColumns()] of columns that are not a map's entries.
    public static final int NO_KEY = -1;

    /// The character between the key's codes and the value's in the descriptor of a map's entries.
    private static final char KEY_SEPARATOR = ':';

    public ColumnLayout {
        columns = List.copyOf(columns);
    }

    /// Returns the columns of a collection of `elementType`, whose layouts `layouts` computes.
    ///
    /// @throws IllegalArgumentException if `elementType` has no layout
    public static ColumnLayout of(Type elementType, Layouts layouts) {
        var kinds = new ArrayList<ColumnContent>();
        addKinds(elementType, layouts, kinds);
        var logicalLayout = logicalLayoutOf(elementType, layouts);
        return new ColumnLayout(
                numbered(kinds), NO_KEY, logicalLayout, CompilingModule.nameOutsideEveryModule(elementType));
    }

    /// Returns the columns of the entries of a map of type `type`: its key's, then its value's.
    public static ColumnLayout ofMap(MapType type, Layouts layouts) {
        var kinds = new ArrayList<ColumnContent>();
        addKinds(type.keyType(), layouts, kinds);
        var keyColumns = kinds.size();
        addKinds(type.valueType(), layouts, kinds);
        var logicalLayout = logicalLayoutOf(type.keyType(), layouts) + "=" + logicalLayoutOf(type.valueType(), layouts);
        var displayName = CompilingModule.nameOutsideEveryModule(type.keyType()) + ", "
                + CompilingModule.nameOutsideEveryModule(type.valueType());
        return new ColumnLayout(numbered(kinds), keyColumns, logicalLayout, displayName);
    }

    /// Returns the columns of a map's key: the first [#keyColumns()].
    public ColumnLayout keyLayout() {
        return new ColumnLayout(columns.subList(0, keyColumns), NO_KEY, "", displayName);
    }

    /// Returns the columns of a map's value, after its key's, numbered as they are among the entry's columns.
    public ColumnLayout valueLayout() {
        return new ColumnLayout(columns.subList(keyColumns, columns.size()), NO_KEY, "", displayName);
    }

    private static String logicalLayoutOf(Type type, Layouts layouts) {
        return Layouts.isCompound(type) ? describe(LayoutDescription.of(type, layouts)) : "";
    }

    /// Returns `kinds` as columns, each numbered within its kind in order.
    private static List<Column> numbered(List<ColumnContent> kinds) {
        var numbers = new EnumMap<ColumnKind, Integer>(ColumnKind.class);
        var columns = new ArrayList<Column>();
        for (var content : kinds) {
            var number = numbers.getOrDefault(content.kind(), 0);
            numbers.put(content.kind(), number + 1);
            columns.add(new Column(content.kind(), number, content.counted()));
        }
        return columns;
    }

    /// Adds the kinds of the columns of `type`'s scalars to `kinds`, in layout order. A struct's fields follow
    /// each other, nested structs flattened; a sum type, an `Option` or a `Result` has its tag, then its pool
    /// slots, whose kind is their scalar's: a `bool` or a tag in an `int` pool slot stays an `int` column. A
    /// reference scalar of a counted class (a collection or function field, or a pool slot of storages or
    /// function values) makes a column flagged with that class.
    private static void addKinds(Type type, Layouts layouts, List<ColumnContent> kinds) {
        switch (type) {
            case StructType struct -> {
                for (var field : struct.symbol().fields()) {
                    addKinds(field.type(), layouts, kinds);
                }
            }
            case SumType _, OptionType _, ResultType _ -> {
                var scalars = layouts.layoutOf(type).scalars();
                kinds.add(new ColumnContent(ColumnKind.TAG, null));
                for (var scalar : scalars.subList(1, scalars.size())) {
                    kinds.add(contentOf(scalar));
                }
            }
            case BuiltinType.BOOL -> kinds.add(new ColumnContent(ColumnKind.BOOL, null));
            default -> {
                for (var scalar : layouts.layoutOf(type).scalars()) {
                    kinds.add(contentOf(scalar));
                }
            }
        }
    }

    private static ColumnContent contentOf(Scalar scalar) {
        return switch (scalar.kind()) {
            case INT -> new ColumnContent(ColumnKind.INT, null);
            case FLOAT -> new ColumnContent(ColumnKind.FLOAT, null);
            case LONG -> new ColumnContent(ColumnKind.LONG, null);
            case REFERENCE -> new ColumnContent(ColumnKind.REFERENCE, CountedClass.holding(scalar.jvmClass()));
        };
    }

    /// Returns the text of `description` in a descriptor.
    private static String describe(LayoutDescription description) {
        if (description.variants().isEmpty()) {
            return describeFields(description.fields());
        }
        var variants = new ArrayList<String>();
        for (var variant : description.variants()) {
            variants.add(variant.name() + "#" + variant.tag() + describeFields(variant.fields()));
        }
        return "[" + String.join("|", variants) + "]";
    }

    private static String describeFields(List<FieldDescription> fields) {
        var described = new ArrayList<String>();
        for (var field : fields) {
            var slots = new ArrayList<String>();
            for (var slot : field.slots()) {
                slots.add(Integer.toString(slot));
            }
            described.add(field.name() + ":" + String.join(",", slots));
        }
        return "{" + String.join(";", described) + "}";
    }

    /// Returns the number of columns of kind `kind`.
    public int count(ColumnKind kind) {
        var count = 0;
        for (var column : columns) {
            if (column.kind() == kind) {
                count++;
            }
        }
        return count;
    }

    /// Returns the shape descriptor of these columns.
    public String descriptor() {
        var descriptor = new StringBuilder();
        for (var position = 0; position < columns.size(); position++) {
            if (position == keyColumns) {
                descriptor.append(KEY_SEPARATOR);
            }
            descriptor.append(columns.get(position).code());
        }
        if (keyColumns == columns.size()) {
            descriptor.append(KEY_SEPARATOR);
        }
        return descriptor
                .append(ColumnShape.SECTION_SEPARATOR)
                .append(logicalLayout)
                .append(ColumnShape.SECTION_SEPARATOR)
                .append(displayName)
                .toString();
    }

    /// What a column holds before it is numbered: its kind, and the class of its counted objects if its values
    /// are counted scalars.
    private record ColumnContent(ColumnKind kind, @Nullable CountedClass counted) {}

    /// One column.
    ///
    /// @param kind its kind
    /// @param number its number among the columns of its kind, in layout order
    /// @param counted for a reference column whose values are counted scalars, the class of their counted
    ///     objects; `null` otherwise
    public record Column(
            ColumnKind kind, int number, @Nullable CountedClass counted) {

        /// Returns the column's code in a shape descriptor.
        public char code() {
            return counted == null ? kind.code() : counted.code();
        }
    }
}
