package be.imgn.script.internal.save;

import be.imgn.script.internal.runtime.support.CoroutineFrame;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

/// The entries of a save's `COROUTINES` section (milestone 10 design 6.1), numbered as the writer meets them: the
/// live coroutines first, in start order, which is then their entry order; then the coroutines that ended, which
/// only handles and joins refer to, in the order the walk first meets them, the walk of the live sets included.
final class CoroutineTable {

    /// Each entry's index, by coroutine: only answers whether a coroutine was met before, never iterated.
    private final IdentityHashMap<CoroutineFrame, Integer> indices = new IdentityHashMap<>();

    private final List<CoroutineFrame> entries = new ArrayList<>();

    /// Creates the table whose first entries are `live`, the live coroutines in start order.
    CoroutineTable(List<CoroutineFrame> live) {
        SaveWork.charge(live.size());
        live.forEach(this::note);
    }

    /// Notes `coroutine`, numbering it if it is new.
    void note(CoroutineFrame coroutine) {
        if (!indices.containsKey(coroutine)) {
            indices.put(coroutine, entries.size());
            entries.add(coroutine);
        }
    }

    /// Returns the index of `coroutine`, which the walk met.
    ///
    /// @throws IllegalStateException if the walk did not meet it
    int indexOf(CoroutineFrame coroutine) {
        var index = indices.get(coroutine);
        if (index == null) {
            throw new IllegalStateException("cannot save: a coroutine was not met by the walk");
        }
        return index;
    }

    /// Returns the entries met so far, in index order: a list that grows as the walk meets more.
    List<CoroutineFrame> entries() {
        return entries;
    }
}
