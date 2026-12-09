package be.imgn.script.internal.semantics;

/// The type `Option<T>` (milestone 4 design 3.1): the sum type `Some(T) | None`.
///
/// @param valueType `T`, the type of the value `Some` holds
public record OptionType(Type valueType) implements Type {

    @Override
    public String displayName() {
        return "Option<" + valueType.displayName() + ">";
    }
}
