package be.imgn.script;

/// Decides what becomes of saved state that the current code does not match (milestone 7 design 9.5): restoring
/// a save ([Vm#restore(SavedVm, java.util.List, Migration)]) or reloading modules
/// ([Vm#installReload(java.util.List, Migration)]) asks it once for each [Mismatch], and its [Resolution] says
/// whether to fail, or how to carry on. A reload asks it about the same mismatches, with the same outcomes, as
/// a restore of the same state with the new code would, except those only a changed engine or host causes.
///
/// The hook runs on the VM's thread, while the save is matched, before anything in the VM changes; it may not
/// call the VM. It is asked once per element of the saved schema (one [Mismatch.FieldMissing] for a field,
/// however many values hold it), and once per value-level problem, in the matcher's order: modules, coroutine
/// functions, variables, host variables, types, type changes, fields and variants, functions, events, host arrays,
/// then values as they are met. An answer the mismatch does not accept counts as [Resolution#fail()], and the
/// failure says so. An exception the hook throws propagates unchanged, and the VM is left as it was.
///
/// A known limit: renaming an event (`rename` on a [Mismatch.EventMissing]) carries the subscriptions saved on
/// it to the current event, but not the declared handlers of the event: a declared handler is known by its
/// event's path, so the saved lambdas written inside a handler of the renamed event find no partner and are
/// asked about as [Mismatch.FunctionMissing].
///
/// @since 0.1.0
@FunctionalInterface
public interface Migration {

    /// The default migration: accepts a [Mismatch.LambdaSubstituted] whose substitution is unique, and fails
    /// every other mismatch.
    ///
    /// @since 0.1.0
    Migration DEFAULT = mismatch -> mismatch instanceof Mismatch.LambdaSubstituted substituted && substituted.unique()
            ? Resolution.accept()
            : Resolution.fail();

    /// Returns what to do about `mismatch`.
    ///
    /// @param mismatch the mismatch, never `null`
    /// @return the resolution; `null` counts as [Resolution#fail()]
    /// @since 0.1.0
    Resolution resolve(Mismatch mismatch);
}
