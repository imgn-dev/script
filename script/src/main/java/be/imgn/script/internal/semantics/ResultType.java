package be.imgn.script.internal.semantics;

/// The type `Result<T, E>`: the sum type `Ok(T) | Err(E)` of scripts (milestone 4 design 3.2), and the type of a call
/// of a Java method or constructor that maps exceptions to results (milestone 3 design 6.2), either the call's value
/// or the error a mapped exception gave.
///
/// @param valueType `T`, the value of `Ok`: for a mapped call, its result as scripts see it, unit for a `void` method
/// @param errorType `E`, the value of `Err`: for a mapped call, the declared class of the mapped exceptions, or
///     `string` for their message
public record ResultType(Type valueType, Type errorType) implements Type {

    @Override
    public String displayName() {
        return "Result<" + valueType.displayName() + ", " + errorType.displayName() + ">";
    }
}
