package be.imgn.script.internal.semantics;

/// A type of the script language: the built-in types, the types of Java values (milestone 3 design 3.1), the
/// struct, sum, `Option` and `Result` types (milestone 4), the counted types: collections (milestone 5) and
/// functions (milestone 6), `Subscription` (milestone 6) and `Coroutine` (milestone 10).
public sealed interface Type
        permits BuiltinType,
                JavaClassType,
                NullableType,
                OpaqueType,
                JavaPrimitiveType,
                NullType,
                ResultType,
                StructType,
                SumType,
                OptionType,
                NeverType,
                SubscriptionType,
                CoroutineType,
                CountedType {

    /// Returns the name diagnostics use for this type, as a script writes it (`i32`, `string`, `Monster?`), or as
    /// diagnostics describe a type scripts cannot write (`<opaque com.example.Handle>`, `long`, `null`).
    String displayName();

    /// Returns whether this is the error type, which stands for an expression whose type could not be computed and
    /// suppresses further diagnostics about it.
    default boolean isError() {
        return this == BuiltinType.ERROR;
    }
}
