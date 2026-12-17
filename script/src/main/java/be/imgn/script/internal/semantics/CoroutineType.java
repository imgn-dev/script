package be.imgn.script.internal.semantics;

/// The type `Coroutine` (milestone 10 design 2.5): the handle of a coroutine, which `start` yields, and whose
/// members `done` and `cancel()` query and end it. Like a `Subscription`, a handle is a reference scalar that is
/// not counted: copies refer to the same coroutine, which the VM's scheduler, not the handle, holds. It has no
/// `==`, no type parameter, cannot be a map key, nullable, or crossed to the host.
public enum CoroutineType implements Type {
    COROUTINE;

    /// The name scripts write the type with.
    public static final String NAME = "Coroutine";

    @Override
    public String displayName() {
        return NAME;
    }
}
