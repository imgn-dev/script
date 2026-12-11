package be.imgn.script.internal.semantics;

import java.util.ArrayDeque;

/// The rule of map keys (milestone 5 design 1.1): a key type is `i32`, `f32`, `bool`, `string`, `string?`, or a
/// struct, sum type, `Option` or `Result` whose scalars are all of those, nested at any depth. Java references have no
/// hash that does not depend on identity, and a collection key could be changed through another holder.
final class MapKeys {

    private MapKeys() {}

    /// Returns whether `type` can be the key type of a map. Its fields must be resolved: a struct or sum type of the
    /// module is checked once the module's types are.
    static boolean isValidKey(Type type) {
        // A walk with a work list: a key type cannot contain itself by value (E0257), so the walk ends.
        var pending = new ArrayDeque<Type>();
        pending.push(type);
        while (!pending.isEmpty()) {
            var next = pending.pop();
            if (!addParts(next, pending)) {
                return false;
            }
        }
        return true;
    }

    /// Adds the types `type` is made of to `pending`; returns `false` if `type` itself cannot be part of a key.
    private static boolean addParts(Type type, ArrayDeque<Type> pending) {
        switch (type) {
            case BuiltinType _ -> {
                return true;
            }
            case NullableType(var base) -> {
                return base == BuiltinType.STRING;
            }
            case StructType struct -> struct.symbol().fields().forEach(field -> pending.push(field.type()));
            case SumType sum -> {
                for (var variant : sum.symbol().variants()) {
                    variant.fields().forEach(field -> pending.push(field.type()));
                }
            }
            case OptionType option -> pending.push(option.valueType());
            case ResultType result -> {
                pending.push(result.valueType());
                pending.push(result.errorType());
            }
            default -> {
                return false;
            }
        }
        return true;
    }
}
