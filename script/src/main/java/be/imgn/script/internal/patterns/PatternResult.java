package be.imgn.script.internal.patterns;

import org.jspecify.annotations.Nullable;

/// What the pattern analysis found about one `match` or `if let`.
///
/// @param checked whether it was checked in full: its scrutinee has a type, none of its patterns has an error, and
///     its analysis stayed within the budgets
/// @param tree its decision tree; `null` when it was not checked, when the check found an error (a `match` that
///     misses a value, an `if let` that cannot fail), and for milestone 3's `if let` conditions over a nullable
///     value or a mapped call, which keep their own lowering
public record PatternResult(boolean checked, @Nullable DecisionTree tree) {}
