package be.imgn.script.internal.semantics;

/// The type `List<T>` (milestone 5 design 1.1): a growable sequence.
///
/// @param elementType `T`, the type of the elements
public record ListType(Type elementType) implements CollectionType {

    @Override
    public String displayName() {
        return "List<" + elementType.displayName() + ">";
    }
}
