package be.imgn.script.internal.layout;

import be.imgn.script.internal.runtime.support.ColumnShape;
import be.imgn.script.internal.semantics.BuiltinType;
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
/// @param columns the columns, in layout order
/// @param logicalLayout the element's logical layout, as the descriptor writes it
/// @param displayName the element type's display name
public record ColumnLayout(List<Column> columns, String logicalLayout, String displayName) {

    public ColumnLayout {
        columns = List.copyOf(columns);
    }

    /// Returns the columns of a collection of `elementType`, whose layouts `layouts` computes.
    ///
    /// @throws IllegalArgumentException if `elementType` has no layout
    public static ColumnLayout of(Type elementType, Layouts layouts) {
        var kinds = new ArrayList<ColumnContent>();
        addKinds(elementType, layouts, kinds);
        var numbers = new EnumMap<ColumnKind, Integer>(ColumnKind.class);
        var columns = new ArrayList<Column>();
        for (var content : kinds) {
            var number = numbers.getOrDefault(content.kind(), 0);
            numbers.put(content.kind(), number + 1);
            columns.add(new Column(content.kind(), number, content.collection()));
        }
        var logicalLayout = Layouts.isCompound(elementType) ? describe(LayoutDescription.of(elementType, layouts)) : "";
        return new ColumnLayout(columns, logicalLayout, elementType.displayName());
    }

    /// Adds the kinds of the columns of `type`'s scalars to `kinds`, in layout order. A struct's fields follow each
    /// other, nested structs flattened; a sum type, an `Option` or a `Result` has its tag, then its pool
    /// slots, whose kind is their scalar's: a `bool` or a tag in an `int` pool slot stays an `int` column. A
    /// reference scalar of a collection's storage class, a collection field or a pool slot of storages, makes a
    /// column flagged with that class.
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
            case REFERENCE -> new ColumnContent(ColumnKind.REFERENCE, CollectionStorage.holding(scalar.jvmClass()));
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
        for (var column : columns) {
            descriptor.append(column.code());
        }
        return descriptor
                .append(ColumnShape.SECTION_SEPARATOR)
                .append(logicalLayout)
                .append(ColumnShape.SECTION_SEPARATOR)
                .append(displayName)
                .toString();
    }

    /// What a column holds before it is numbered: its kind, and the class of its storages if its values are
    /// collections.
    private record ColumnContent(ColumnKind kind, @Nullable CollectionStorage collection) {}

    /// One column.
    ///
    /// @param kind its kind
    /// @param number its number among the columns of its kind, in layout order
    /// @param collection for a reference column whose values are collections, the class of their storages; `null`
    ///     otherwise
    public record Column(
            ColumnKind kind, int number, @Nullable CollectionStorage collection) {

        /// Returns the column's code in a shape descriptor.
        public char code() {
            return collection == null ? kind.code() : collection.code();
        }
    }
}
