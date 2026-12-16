package be.imgn.script;

import be.imgn.script.internal.runtime.Watches;

/// A watch of a variable of a VM, or of a struct field inside one, created by [Vm#watch(String, String, Runnable)] or
/// [Vm#watch(String, Runnable)]: the VM calls its listener once the watched value changed.
///
/// The VM compares each watched value with its value at the last comparison, or at the watch's creation, at the end
/// of each outermost host operation: a call into the VM from the host, a snippet, a raise, a transaction, a host write
/// of a global variable outside a call, an installation, and a whole `loadAll`, reload or restore. Nothing is compared
/// inside a call. Values are compared by sameness: an `f32` by its bits (`NaN` is the same as itself, `-0.0` differs
/// from `0.0`), a string by its characters, a Java object, a function value or a subscription by identity, a
/// collection element by element, a struct or a sum type by variant, then field by field. A value changed and changed
/// back within one call has not changed; a rolled-back transaction changes nothing.
///
/// Listeners run in the order their watches were created, on the VM's thread, after the operation returned or
/// trapped. The VM operations a listener starts run normally, but their changes are compared at the next outermost
/// operation, so a listener that writes a watched value does not run again at once. A listener's exception propagates
/// from the operation that delivered it, and the listeners not called yet are called at the next delivery; if the
/// operation trapped, the trap propagates, the listener's exception added to it as suppressed.
///
/// A watch follows its variable by name: when a reload removes the variable, or changes its type so that the field
/// path no longer resolves, the watch fires once, stays active, and fires again when the variable returns. Watches
/// are not saved.
///
/// @since 0.1.0
public final class Watch {

    private final Watches.Watch watch;

    Watch(Watches.Watch watch) {
        this.watch = watch;
    }

    /// Stops the watch: its listener is not called again, even for a change compared already. Does nothing if the
    /// watch is stopped.
    ///
    /// @since 0.1.0
    public void cancel() {
        watch.cancel();
    }

    /// Returns whether the watch is active: not cancelled.
    ///
    /// @return whether the watch is active
    /// @since 0.1.0
    public boolean isActive() {
        return watch.isActive();
    }
}
