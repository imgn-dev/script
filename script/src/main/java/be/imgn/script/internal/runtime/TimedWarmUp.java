package be.imgn.script.internal.runtime;

/// Runs the timed warm-up ([RuntimeWarmUp#runTimed()]) once per process, before the first VM of a timed engine is
/// created (milestone 9 design 4.3), as [MeteredWarmUp] runs the metered one: a process that never times loads none
/// of it.
final class TimedWarmUp {

    static {
        RuntimeWarmUp.runTimed();
    }

    private TimedWarmUp() {}

    /// Returns once the timed warm-up has run; the first call runs it.
    static void ensureDone() {
        // Calling a static method initialises the class, which runs the warm-up; there is nothing else to do.
    }
}
