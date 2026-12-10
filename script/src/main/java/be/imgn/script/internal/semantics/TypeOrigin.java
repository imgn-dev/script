package be.imgn.script.internal.semantics;

/// Where a struct or sum type is declared: in a module, by the engine, or built into the language. Two types of the
/// same name and shape but declared in different places are different types (milestone 4 design 9).
public sealed interface TypeOrigin {

    /// A type a module declares.
    ///
    /// @param moduleName the name of the declaring module
    record ModuleOrigin(String moduleName) implements TypeOrigin {}

    /// A struct the engine declares from a Java record (milestone 4 design 8.1): visible to every module and
    /// snippet of the engine's VMs, and never redefined.
    record EngineOrigin() implements TypeOrigin {}

    /// A type built into the language, such as `vec2`.
    record BuiltInOrigin() implements TypeOrigin {}
}
