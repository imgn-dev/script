package be.imgn.script.internal.runtime.support;

/// Compares the keys of two entries of a map being loaded (milestone 7 design V9), for
/// [MapStorage#indexLoadedKeys(int[], int[], int, KeyEquality, ProbeBudget)]. For the runtime.
public interface KeyEquality {

    /// Returns whether the keys of the entries `first` and `second`, whose hashes are equal, are equal (the identity
    /// rule of `docs/language/06-expressions.md` 6.3), charging `budget` one unit per key unit it compares.
    boolean equalKeys(int first, int second, ProbeBudget budget);
}
