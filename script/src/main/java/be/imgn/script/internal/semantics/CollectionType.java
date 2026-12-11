package be.imgn.script.internal.semantics;

/// The type of a collection whose elements are stored as columns (milestone 5 design 1.1): `Array<T>`, `List<T>` or
/// `Map<K, V>`. Its values are one reference scalar, a `ColumnStorage` for arrays and lists, a `MapStorage` for maps
/// (design 2.2). Its type arguments are invariant (design 1.1).
public sealed interface CollectionType extends CountedType permits ArrayType, ListType, MapType {

    /// Returns `T`, the type of the elements; for a map, `V`, the type of its values.
    Type elementType();
}
