package be.imgn.script.internal.semantics;

/// The type of the values of a sum type (milestone 4 design 2). Two sum types are equal when they have the same
/// symbol: each declaration is its own type.
///
/// @param symbol the sum type's declaration
public record SumType(SumTypeSymbol symbol) implements Type {

    @Override
    public String displayName() {
        return symbol.displayName();
    }
}
