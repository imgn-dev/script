package be.imgn.script.internal.semantics;

/// One arm of a bound `if`: a `bool` condition and the block that runs when it holds.
///
/// @param condition the condition
/// @param block the block
public record BoundIfArm(BoundExpression condition, BoundBlock block) {}
