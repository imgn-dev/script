package be.imgn.script.internal.semantics;

/// A place that one scalar of a compound value is stored into by a [BoundStatement.ScalarAssignment] (milestone 4
/// design 7.5): lowering creates these, the binder never does.
public sealed interface ScalarPlace {

    /// A scalar local variable, one of those a compound local is taken apart into.
    record LocalPlace(LocalVariable variable) implements ScalarPlace {}

    /// The cell of a scalar module variable, one of those a compound module variable is taken apart into (design 7.6).
    record CellPlace(ModuleVariableSymbol variable) implements ScalarPlace {}

    /// The cell of one scalar of a global variable of a struct type (design 7.6).
    record GlobalCellPlace(GlobalScalar scalar) implements ScalarPlace {}
}
