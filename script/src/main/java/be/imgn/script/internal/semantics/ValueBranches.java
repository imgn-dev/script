package be.imgn.script.internal.semantics;

import org.jspecify.annotations.Nullable;

/// The branches of an `if` or the arms of a `match` used as a value, which
/// [ExpressionBinder#bindBranches(ValueBranches, Type)] binds in the order that gives each its expected type
/// (milestone 4 design 3.4).
interface ValueBranches {

    /// Returns how many branches there are.
    int count();

    /// Returns whether the value of the branch of index `index`, as written, has a type only where one is expected.
    boolean needsExpectedType(int index);

    /// Binds the branch of index `index` in the scope of its condition or pattern, where a value of type `expected`
    /// is expected, if not `null`.
    BoundBlock bind(int index, @Nullable Type expected);
}
