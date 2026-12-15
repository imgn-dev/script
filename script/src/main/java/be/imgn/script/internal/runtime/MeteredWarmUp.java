package be.imgn.script.internal.runtime;

/// Runs the metered warm-up ([RuntimeWarmUp#runMetered()]) once per process, before the first VM of a metered
/// engine is created (milestone 8 design 4.2), as [WarmUp] runs the warm-up of every VM: a process that never
/// meters loads none of it.
final class MeteredWarmUp {

    static {
        RuntimeWarmUp.runMetered();
    }

    private MeteredWarmUp() {}

    /// Returns once the metered warm-up has run; the first call runs it.
    static void ensureDone() {
        // Calling a static method initialises the class, which runs the warm-up; there is nothing else to do.
    }
}
