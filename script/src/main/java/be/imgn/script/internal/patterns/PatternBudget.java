package be.imgn.script.internal.patterns;

/// The budget of work of the pattern analysis of one module or snippet (milestone 4 design 4.6, "Budget").
///
/// The unit is one row scanned or one pattern cell built: a matrix built from another charges the rows of the other
/// it scanned, then its rows times its columns, but for a default matrix of the usefulness check, which shares the
/// rows it keeps and charges only the rows it scanned. One `match` or `if let` may spend
/// [#PER_MATCH] units, opened by [#startMatch()], and the module [#PER_MODULE] in total, what each match spent
/// counting toward it even when it exceeded its own budget. A charge past either budget throws [Exhausted], which
/// the analysis catches; once the module's budget is exhausted, [#startMatch()] says so for every later match.
final class PatternBudget {

    /// The units one `match` or `if let` may spend.
    static final long PER_MATCH = 1_600_000;

    /// The units the matches of one module may spend together.
    static final long PER_MODULE = 20_000_000;

    private final long perMatch;
    private final long perModule;
    private long spentByMatch;
    private long spentByModule;

    PatternBudget() {
        this(PER_MATCH, PER_MODULE);
    }

    /// Creates a budget with other limits, for tests.
    PatternBudget(long perMatch, long perModule) {
        this.perMatch = perMatch;
        this.perModule = perModule;
    }

    /// Opens the budget of the next match, and returns whether the module's budget still allows it to be checked.
    boolean startMatch() {
        spentByMatch = 0;
        return !moduleExhausted();
    }

    /// Charges `units` to the current match and to the module.
    ///
    /// @throws Exhausted if the module's budget or the match's is exceeded
    void charge(long units) {
        spentByMatch += units;
        spentByModule += units;
        if (moduleExhausted()) {
            throw new Exhausted(true);
        }
        if (spentByMatch > perMatch) {
            throw new Exhausted(false);
        }
    }

    /// Returns the units the module has spent.
    long spentByModule() {
        return spentByModule;
    }

    private boolean moduleExhausted() {
        return spentByModule > perModule;
    }

    /// Thrown when a charge exceeds a budget: the module's if `module`, else the match's. It has no stack trace,
    /// since it only unwinds the analysis of one match.
    static final class Exhausted extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final boolean module;

        Exhausted(boolean module) {
            super(
                    module ? "the module's pattern budget is exhausted" : "the match's pattern budget is exhausted",
                    null,
                    false,
                    false);
            this.module = module;
        }

        /// Returns whether the module's budget, rather than the match's, is exhausted.
        boolean module() {
            return module;
        }
    }
}
