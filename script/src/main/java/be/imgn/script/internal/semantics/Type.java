package be.imgn.script.internal.semantics;

/// A type of the script language: the built-in types, the types of Java values (milestone 3 design 3.1), the struct,
/// sum, `Option` and `Result` types (milestone 4), and the collection types (milestone 5). Later milestones add maps
/// and function types as further implementations.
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
                CollectionType {

    /// Returns the name diagnostics use for this type, as a script writes it (`i32`, `string`, `Monster?`), or as
    /// diagnostics describe a type scripts cannot write (`<opaque com.example.Handle>`, `long`, `null`).
    String displayName();

    /// Returns whether this is the error type, which stands for an expression whose type could not be computed and
    /// suppresses further diagnostics about it.
    default boolean isError() {
        return this == BuiltinType.ERROR;
    }
}
