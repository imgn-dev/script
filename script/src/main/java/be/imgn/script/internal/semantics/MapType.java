package be.imgn.script.internal.semantics;

/// The type `Map<K, V>` (milestone 5 design 1.1): keys mapped to values, iterated in insertion order. Its values are
/// one reference scalar, a `MapStorage` (design 2.2), whose entries hold the key's columns, then the value's (design
/// 4.4). Its type arguments are invariant. As a [CollectionType], its elements are its values: `m[k]` reads one, and
/// `for k, v in m` iterates them with their keys.
///
/// @param keyType `K`, the type of the keys: scalars, and structs and sum types made only of them (E0283)
/// @param valueType `V`, the type of the values
public record MapType(Type keyType, Type valueType) implements CollectionType {

    @Override
    public Type elementType() {
        return valueType;
    }

    @Override
    public String displayName() {
        return "Map<" + keyType.displayName() + ", " + valueType.displayName() + ">";
    }
}
