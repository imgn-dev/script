package be.imgn.script.internal.runtime.support;

/// The work a load may spend rebuilding the indices of the maps it reads (milestone 7 design V9, R2-S8): 64 units
/// per byte of input, each probe of an index costing one unit and each key comparison one more per key unit it
/// compares. Keys a natural game builds stay far below it; keys chosen to collide exhaust it, and the load fails
/// instead of running for minutes. For the runtime; used on one thread.
public final class ProbeBudget {

    /// The units each byte of input gives.
    public static final int UNITS_PER_INPUT_BYTE = 64;

    private long remaining;

    private ProbeBudget(long units) {
        this.remaining = units;
    }

    /// Returns the budget of a load of `inputLength` bytes.
    public static ProbeBudget forInput(int inputLength) {
        return new ProbeBudget((long) UNITS_PER_INPUT_BYTE * inputLength);
    }

    /// Spends `units` and returns whether the budget still holds: once it is exhausted, it stays exhausted.
    public boolean charge(long units) {
        remaining -= units;
        return remaining >= 0;
    }

    /// Returns whether more was spent than the budget allows.
    public boolean isExhausted() {
        return remaining < 0;
    }
}
