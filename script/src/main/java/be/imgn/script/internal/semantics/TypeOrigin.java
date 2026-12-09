package be.imgn.script.internal.semantics;

/// Where a struct or sum type is declared: in a module, or built into the language. Two types of the same name and
/// shape but declared in different places are different types (milestone 4 design 9).
public sealed interface TypeOrigin {

    /// A type a module declares.
    ///
    /// @param moduleName the name of the declaring module
    record ModuleOrigin(String moduleName) implements TypeOrigin {}

    /// A type built into the language, such as `vec2`.
    record BuiltInOrigin() implements TypeOrigin {}
}
