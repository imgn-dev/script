package be.imgn.script.internal.semantics;

/// One arm of a bound `if`: a condition and the block that runs when it holds.
///
/// @param condition the condition: a `bool` expression or the test of an `if let`
/// @param block the block, in which the variable an `if let` binds is in scope
public record BoundIfArm(BoundCondition condition, BoundBlock block) {

    /// Creates an arm taken when the `bool` expression `condition` is `true`.
    public BoundIfArm(BoundExpression condition, BoundBlock block) {
        this(new BoundCondition.BooleanCondition(condition), block);
    }
}
