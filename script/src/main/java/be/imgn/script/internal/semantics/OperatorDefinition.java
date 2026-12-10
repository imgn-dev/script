package be.imgn.script.internal.semantics;

/// An operator definition of a struct or sum type (milestone 4 design 5): the operator it defines, and the function
/// that computes it, whose signature is unknown when the definition is malformed (E0264, E0265, E0266, or a syntax
/// error), so that the operations that would call it report nothing more.
///
/// @param operator the operator defined
/// @param function the function the operator's uses call
public record OperatorDefinition(OverloadableOperator operator, FunctionSymbol function) {}
