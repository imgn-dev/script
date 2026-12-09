package be.imgn.script.internal.semantics;

/// Something a name in a script can refer to: a local variable, a function, a constant or a module variable.
///
/// Symbols are compared by identity: two locals with the same name and type are still different variables.
public sealed interface Symbol permits LocalVariable, FunctionSymbol, ConstantSymbol, ModuleVariableSymbol {

    String name();
}
