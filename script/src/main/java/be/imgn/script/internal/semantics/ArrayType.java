package be.imgn.script.internal.semantics;

/// The type `Array<T>` (milestone 5 design 1.1): a sequence whose length is fixed when it is made.
///
/// @param elementType `T`, the type of the elements
public record ArrayType(Type elementType) implements CollectionType {

    @Override
    public String displayName() {
        return "Array<" + elementType.displayName() + ">";
    }
}
