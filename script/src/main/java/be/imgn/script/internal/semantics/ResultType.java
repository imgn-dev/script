package be.imgn.script.internal.semantics;

/// The type of a call of a Java method or constructor that maps exceptions to results (milestone 3 design 6.2):
/// `Result<T, E>`, either the call's value or the error a mapped exception gave. Until milestone 4 a value of this
/// type exists only as the scrutinee of an `if let`, directly (design 6.3), which matches it with `Ok(p)` or `Err(p)`.
///
/// @param valueType `T`: the call's result as scripts see it, unit for a `void` method
/// @param errorType `E`: the declared class of the mapped exceptions, or `string` for their message
public record ResultType(Type valueType, Type errorType) implements Type {

    @Override
    public String displayName() {
        return "Result<" + valueType.displayName() + ", " + errorType.displayName() + ">";
    }
}
