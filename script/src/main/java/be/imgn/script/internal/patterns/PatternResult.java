package be.imgn.script.internal.patterns;

/// What the pattern analysis found about one `match` or `if let`.
///
/// @param checked whether it was checked in full: its scrutinee has a type, none of its patterns has an error, and
///     its analysis stayed within the budgets
public record PatternResult(boolean checked) {}
