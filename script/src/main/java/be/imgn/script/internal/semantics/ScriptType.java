package be.imgn.script.internal.semantics;

/// A type of the script language. Milestone 0 has only the built-in types; later milestones add structs, sum types,
/// collections, function types and Java class types as further implementations.
public sealed interface ScriptType permits BuiltinType {

    /// Returns the name diagnostics use for this type, as a script writes it (`i32`, `string`).
    String displayName();

    /// Returns whether this is the error type, which stands for an expression whose type could not be computed and
    /// suppresses further diagnostics about it.
    default boolean isError() {
        return this == BuiltinType.ERROR;
    }
}
