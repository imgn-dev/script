package be.imgn.script.internal.semantics;

/// The type of a collection whose elements are stored as columns (milestone 5 design 1.1): `Array<T>` or `List<T>`.
/// Its values are one reference scalar, a `ColumnStorage` (design 2.2). Its type argument is invariant (design 1.1).
public sealed interface CollectionType extends Type permits ArrayType, ListType {

    /// Returns `T`, the type of the elements.
    Type elementType();
}
