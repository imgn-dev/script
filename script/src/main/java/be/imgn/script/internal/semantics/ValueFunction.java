package be.imgn.script.internal.semantics;

/// A function whose installation constant a [BoundExpression.FunctionConstant] denotes (milestone 6 design 1.2
/// rule 5, 2.2): a function of the module, or a lambda that captures nothing.
public sealed interface ValueFunction permits FunctionSymbol, LambdaSymbol {}
