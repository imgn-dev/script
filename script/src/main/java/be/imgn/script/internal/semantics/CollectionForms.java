package be.imgn.script.internal.semantics;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// Which collection types have `==` and a text form (milestone 5 design 1.6), and what their text forms run.
///
/// A collection has `==` when its element type does (a map's keys always do), and a struct, a sum type, an
/// `Option` or a `Result` holding collections has it when each collection it holds by value does: so `a == b`
/// binds exactly when it binds on two values of each element type. A collection has a text form when every
/// element type (keys and values for maps) has one: the scalar types but `()`, `string?` (whose `null` is
/// written `null`), the built-in structs, the structs and sum types that declare `toString`, and collections of
/// those.
///
/// A function value and a subscription have neither (milestone 6 design 1.1, 9.3), so no collection, struct, sum
/// type, `Option` or `Result` that holds one has `==`, and no collection that holds one has a text form.
public final class CollectionForms {

    private CollectionForms() {}

    /// Returns whether two values of `type`, both valid, can be compared with `==` and `!=` (milestone 4 design
    /// 1.3, milestone 5 design 1.6). A type that is neither a collection nor holds one has `==` when the
    /// operator table says so, which this does not decide: it returns `true` for any such type. A type that
    /// holds a function type, `Subscription` or `Coroutine`, at any depth, has no `==`.
    public static boolean hasEquality(Type type) {
        // A walk with a work list: recursive data reaches its own types again, each seen once in each position.
        var pending = new ArrayDeque<Position>();
        Set<Position> seen = new HashSet<>();
        pending.push(new Position(type, false));
        while (!pending.isEmpty()) {
            var position = pending.pop();
            if (!seen.add(position)) {
                continue;
            }
            if (position.type() instanceof FunctionType
                    || position.type() == SubscriptionType.SUBSCRIPTION
                    || position.type() == CoroutineType.COROUTINE
                    || (position.element() && !elementHasEquality(position.type()))) {
                return false;
            }
            addParts(position.type(), pending);
        }
        return true;
    }

    /// Adds to `pending` the types a value of `type` holds by value: a collection's element type (a map's key type
    /// too), as elements, or a compound value's field types, as fields.
    private static void addParts(Type type, ArrayDeque<Position> pending) {
        switch (type) {
            case MapType map -> {
                pending.push(new Position(map.keyType(), true));
                pending.push(new Position(map.valueType(), true));
            }
            case CollectionType collection -> pending.push(new Position(collection.elementType(), true));
            case StructType struct -> {
                for (var field : struct.symbol().fields()) {
                    pending.push(new Position(field.type(), false));
                }
            }
            case SumType _, OptionType _, ResultType _ -> addVariantFields(type, pending);
            default -> {
                // A scalar holds nothing.
            }
        }
    }

    private static void addVariantFields(Type type, ArrayDeque<Position> pending) {
        for (var tag = 0; tag < BuiltinVariants.variantCount(type); tag++) {
            for (var field : BuiltinVariants.fieldsOf(type, tag)) {
                pending.push(new Position(field.type(), false));
            }
        }
    }

    /// Returns whether `==` applies to two elements of type `type` as it applies to two values of that type outside a
    /// collection, as far as their own type decides: not on opaque Java values, nullable or not (milestone 3 design
    /// 3.3), which have no `==`; a collection or a compound value is decided by its parts.
    private static boolean elementHasEquality(Type type) {
        var base = NullableType.nonNullBase(type);
        return !(base instanceof OpaqueType) && !(base instanceof JavaPrimitiveType);
    }

    /// Returns whether a value of `type`, a collection type or the type of its elements, keys or values, has a text
    /// form inside a collection (design 1.6).
    public static boolean hasTextForm(Type type) {
        var pending = new ArrayDeque<Type>();
        pending.push(type);
        while (!pending.isEmpty()) {
            var next = pending.pop();
            switch (next) {
                case MapType map -> {
                    pending.push(map.keyType());
                    pending.push(map.valueType());
                }
                case CollectionType collection -> pending.push(collection.elementType());
                default -> {
                    if (!elementHasTextForm(next)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static boolean elementHasTextForm(Type type) {
        return switch (type) {
            case BuiltinType builtin ->
                builtin == BuiltinType.I32
                        || builtin == BuiltinType.I64
                        || builtin == BuiltinType.F32
                        || builtin == BuiltinType.BOOL
                        || builtin == BuiltinType.STRING;
            case NullableType(var base) -> base == BuiltinType.STRING;
            case StructType _, SumType _ -> BuiltinStructs.isBuiltin(type) || toStringOf(type) != null;
            default -> false;
        };
    }

    /// Returns the `toString` method of `type`, a struct or a sum type the module declares, or `null` when it has
    /// none (milestone 4 design 1.5). A built-in struct has none: its text form is built in.
    public static @Nullable FunctionSymbol toStringOf(Type type) {
        var symbol = TypeSymbol.of(type);
        return symbol == null || BuiltinStructs.isBuiltin(type) ? null : symbol.method(TypeDeclarationBinder.TO_STRING);
    }

    /// Returns whether the text form of `type`, a collection type that has one, runs script code: whether some
    /// element, key or value, at any depth of nested collections, is given by its type's `toString` (design 5.3).
    public static boolean textRunsScriptCode(CollectionType type) {
        var pending = new ArrayDeque<Type>();
        pending.push(type);
        while (!pending.isEmpty()) {
            switch (pending.pop()) {
                case MapType map -> {
                    pending.push(map.keyType());
                    pending.push(map.valueType());
                }
                case CollectionType collection -> pending.push(collection.elementType());
                case Type element
                when toStringOf(element) != null -> {
                    return true;
                }
                default -> {
                    // A scalar or a built-in struct: its text form is built in.
                }
            }
        }
        return false;
    }

    /// A type met in [#hasEquality(Type)]'s walk, and whether it is the type of a collection's elements, whose own
    /// `==` the collection's needs, or of a compound value's field, compared as M4 compares it.
    private record Position(Type type, boolean element) {}
}
