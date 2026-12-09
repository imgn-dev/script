package be.imgn.script.internal.semantics;

/// Something a name in a script can refer to: a local variable, a function, a constant, a module variable or a type of
/// the module.
///
/// Symbols are compared by identity: two locals with the same name and type are still different variables.
public sealed interface Symbol
        permits LocalVariable, FunctionSymbol, ConstantSymbol, ModuleVariableSymbol, StructSymbol {

    String name();
}
