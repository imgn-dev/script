package be.imgn.script.internal.runtime;

/// Runs the runtime warm-up ([RuntimeWarmUp]) once per process, before the first VM is created (design 10.2).
///
/// The warm-up runs in this holder's static initialiser rather than in [VmRuntime]'s, so that it can create an ordinary
/// [VmRuntime] and install its module through it: when the warm-up's own runtime calls [#ensureDone()], the JVM lets
/// the
/// thread that is initialising this class through at once, and `VmRuntime`'s own static state is already initialised.
final class WarmUp {

    static {
        RuntimeWarmUp.run();
    }

    private WarmUp() {}

    /// Returns once the warm-up has run; the first call runs it.
    static void ensureDone() {
        // Calling a static method initialises the class, which runs the warm-up; there is nothing else to do.
    }
}
