package be.imgn.script.internal.runtime;

import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.runtime.support.MapStorage;
import be.imgn.script.internal.runtime.support.RuntimeHooks;
import be.imgn.script.internal.runtime.support.Subscription;
import be.imgn.script.internal.save.evolution.DetachedState.HostColumnValues;
import be.imgn.script.internal.vm.Cells;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// One transactional call (milestone 8 design 10.2): what the roots of the VM's state ([VmRoots]) held when it
/// began, and the counted objects it holds meanwhile, so that its rollback puts the state back.
///
/// **Start.** It records each root's value: each module variable's and writable host variable's cell, each
/// registry's array and number of subscriptions made, the handler of each entry of those arrays, the generator's
/// state and a copy of the contents of each host array the engine opts into saves, and opens the journal of the
/// scheduler of coroutines, which records each coroutine before its first change (milestone 10 design 7.4). Then it
/// **retains** each counted object a root references directly: each cell's storage or function value, each entry's
/// handler. So every object reachable from the roots keeps a second holder or a holder that never changes, and
/// copy-on-write never changes it in place (TX5): the objects the recorded values reach are intact at the end.
///
/// **Commit** releases the retains and closes the scheduler's journal. **Rollback**, in TX4's order: writes each
/// recorded cell back, releasing what it holds now (the transaction's retain becomes the cell's); withdraws the
/// subscriptions made since, releasing their handlers, gives back their handlers to the recorded entries the
/// action cancelled (the transaction's retain becomes the entry's), releases the retains of the others, and puts
/// each registry's array and counter back; rolls the scheduler back through its journal; restores the generator
/// and the host arrays' contents, and sets the VM's size back. Counts that a throwable made dirty are not released
/// into, but recounted at the end, which sets the size too.
///
/// Used on the VM's thread, for one transaction, by [VmRuntime#transaction(Runnable)], which checks that it can
/// start and refuses meanwhile what would change the VM's modules, definitions or limits ([HostEntryState]).
final class Transaction {

    private final HostEntryState entryState;
    private final VmRoots roots;
    /// Every root cell: the module variables' cells, then the writable host variables'.
    private final Object[] cells;

    /// The value of each cell of [#cells] when the transaction began, retained if counted.
    private final @Nullable Object[] values;

    private final List<VmRoots.RecordedRegistry> registries;

    /// The entries of every recorded registry, in the order of [#registries].
    private final Subscription[] entries;

    /// The handler of each entry of [#entries] when the transaction began, retained.
    private final @Nullable FunctionValue[] handlers;

    private final long generatorState;
    private final List<RecordedHostArray> hostArrays;

    /// The VM's size when the transaction began, which a rollback sets back (milestone 8 design TX4 item 5).
    private final long size;

    /// Records the roots of `roots`, then retains what they reference directly.
    private Transaction(HostEntryState entryState, VmRoots roots) {
        this.entryState = entryState;
        this.roots = roots;
        var allCells = new ArrayList<Object>();
        for (var module : roots.modules()) {
            allCells.addAll(module.cells());
        }
        for (var entry : roots.hostVariables()) {
            allCells.addAll(VmRoots.cellsOfHostVariable(entry));
        }
        this.cells = allCells.toArray();
        this.values = new Object[cells.length];
        for (var index = 0; index < cells.length; index++) {
            values[index] = Cells.get(cells[index]);
        }
        this.registries = VmRoots.RecordedRegistry.allOf(roots);
        var allEntries = new ArrayList<Subscription>();
        for (var registry : registries) {
            allEntries.addAll(Arrays.asList(registry.entries()));
        }
        this.entries = allEntries.toArray(new Subscription[0]);
        this.handlers = new FunctionValue[entries.length];
        for (var index = 0; index < entries.length; index++) {
            handlers[index] = entries[index].value();
        }
        this.generatorState = roots.generator().state();
        this.size = entryState.meteredSize();
        this.hostArrays = new ArrayList<>();
        for (var binding : roots.savedHostArrays()) {
            hostArrays.add(new RecordedHostArray(binding, binding.length(), binding.contents()));
        }
        retainAll();
        roots.scheduler().openJournal();
    }

    /// Runs `action` as a transaction on the VM whose roots are `roots`: commits if it returns, and rolls back if a
    /// throwable leaves it, which then propagates. If the rollback itself throws, the VM is marked unusable and
    /// that throwable propagates instead (TX8).
    static void run(HostEntryState entryState, VmRoots roots, Runnable action) {
        var transaction = new Transaction(entryState, roots);
        var completed = false;
        try {
            action.run();
            completed = true;
        } finally {
            if (completed) {
                transaction.commit();
            } else {
                transaction.rollBackOrFail();
            }
        }
    }

    /// Retains the counted object of each recorded cell and the handler of each recorded entry. A retain gives the
    /// object itself: between calls, with exact counts, no storage a root references is pinned, and no holder count
    /// nears its maximum.
    private void retainAll() {
        for (var value : values) {
            retain(value);
        }
        for (var handler : handlers) {
            retain(handler);
        }
    }

    /// Releases the retains: an object the action replaced is freed as usual.
    private void commit() {
        roots.scheduler().closeJournal(true, !entryState.countsDirty());
        if (entryState.countsDirty()) {
            // The next recount sets the counts from the roots, which the retains are not.
            return;
        }
        for (var value : values) {
            release(value);
        }
        for (var handler : handlers) {
            release(handler);
        }
    }

    /// Rolls the VM back; marks it unusable if the rollback throws.
    private void rollBackOrFail() {
        var undone = false;
        try {
            rollBack();
            undone = true;
        } finally {
            if (!undone) {
                entryState.markFailed("this VM's transaction rollback failed; create a new VM");
            }
        }
    }

    private void rollBack() {
        RuntimeHooks.reach(RuntimeHooks.TRANSACTION_ROLLBACK);
        var release = !entryState.countsDirty();
        for (var index = 0; index < cells.length; index++) {
            var current = Cells.get(cells[index]);
            Cells.set(cells[index], values[index]);
            if (release) {
                release(current);
            }
        }
        for (var registry : registries) {
            registry.registry().withdrawSince(registry.subscriptions(), release);
        }
        for (var index = 0; index < entries.length; index++) {
            reinstate(entries[index], handlers[index], release);
        }
        registries.forEach(VmRoots.RecordedRegistry::reinstate);
        roots.scheduler().closeJournal(false, release);
        roots.generator().restoreState(generatorState);
        hostArrays.forEach(RecordedHostArray::restore);
        if (release) {
            entryState.setSize(size);
        } else {
            entryState.recount();
        }
    }

    /// Gives `entry` its handler `value` back if the action cancelled it, the transaction's retain becoming the
    /// entry's; otherwise releases the retain if `release`.
    private static void reinstate(Subscription entry, @Nullable FunctionValue value, boolean release) {
        if (value == null) {
            return;
        }
        if (entry.isCancelled()) {
            entry.reinstateHandler(value);
        } else if (release) {
            FunctionValue.release(value);
        }
    }

    /// Retains `value` if it is a counted object, which it holds as it is.
    private static void retain(@Nullable Object value) {
        var heldAsItIs = true;
        if (value instanceof ColumnStorage storage) {
            heldAsItIs = ColumnStorage.retain(storage) == storage;
        } else if (value instanceof MapStorage storage) {
            heldAsItIs = MapStorage.retain(storage) == storage;
        } else if (value instanceof FunctionValue function) {
            heldAsItIs = FunctionValue.retain(function) == function;
        }
        if (!heldAsItIs) {
            throw new IllegalStateException("a root's value was copied when a transaction retained it");
        }
    }

    /// Releases `value` if it is a counted object.
    private static void release(@Nullable Object value) {
        if (value instanceof ColumnStorage storage) {
            ColumnStorage.release(storage);
        } else if (value instanceof MapStorage storage) {
            MapStorage.release(storage);
        } else if (value instanceof FunctionValue function) {
            FunctionValue.release(function);
        }
    }

    /// A host array the engine opts into saves, and its contents when the transaction began (design TX3).
    ///
    /// @param binding the host array
    /// @param length its length then
    /// @param columns a copy of its first `length` elements, by column
    private record RecordedHostArray(HostArrayBinding binding, int length, List<HostColumnValues> columns) {

        void restore() {
            binding.restoreContents(length, columns);
        }
    }
}
