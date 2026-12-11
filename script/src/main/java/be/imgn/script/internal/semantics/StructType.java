package be.imgn.script.internal.semantics;

/// The type of the values of a struct (milestone 4 design 1). Two struct types are equal when they have the same
/// symbol: each declaration is its own type.
///
/// @param symbol the struct's declaration
public record StructType(StructSymbol symbol) implements Type {

    @Override
    public String displayName() {
        return symbol.displayName();
    }
}
