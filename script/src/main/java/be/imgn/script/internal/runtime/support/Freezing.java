package be.imgn.script.internal.runtime.support;

import java.util.ArrayDeque;
import java.util.IdentityHashMap;
import org.jspecify.annotations.Nullable;

/// The freezing of a function value passed to Java (milestone 6 design 5.2, F8): Java gets an immortal copy that
/// shares no mortal object with the VM and nothing with the arena, so that nothing Java keeps is a counted reference.
///
/// A value that freezes as it is (an installation constant, an immortal value without counted captures) is used
/// itself. Otherwise the value, and every mortal or scoped counted object its captures reach, or an immortal one
/// that holds counted objects, is copied once into an immortal object: the copies are memoised by identity, so
/// shared data stays shared in the copy and the cost is linear in the distinct objects reached, and a work list
/// walks them, so that data of any depth freezes without recursion. Nothing of the VM changes: no count, no
/// storage, no arena object.
final class Freezing {

    /// The frozen copy of each object reached so far. Only looked up, never iterated.
    private final IdentityHashMap<Counted, Counted> copies = new IdentityHashMap<>();

    /// The copies whose counted entries are still the originals'.
    private final ArrayDeque<Counted> pending = new ArrayDeque<>();

    private Freezing() {}

    /// Returns the frozen form of `value`: itself if it freezes as it is, else its immortal copy.
    ///
    /// @throws AssertionError if the value, or a function value it reaches, was released, or, under the borrow
    ///     checker, popped from the arena
    static FunctionValue freeze(FunctionValue value) {
        if (value.freezesAsItIs()) {
            return value;
        }
        var freezing = new Freezing();
        var frozen = (FunctionValue) freezing.copyOf(value);
        while (!freezing.pending.isEmpty()) {
            freezing.pending.pop().freezeHeld(freezing);
        }
        return frozen;
    }

    /// Returns what a frozen copy holds in place of `held`, an entry of a counted column or a counted capture:
    /// `held` itself unless it is a counted object that does not freeze as it is, else its one frozen copy.
    @Nullable
    Object frozen(@Nullable Object held) {
        if (held instanceof Counted counted && !counted.freezesAsItIs()) {
            return copyOf(counted);
        }
        return held;
    }

    private Counted copyOf(Counted original) {
        var copy = copies.get(original);
        if (copy == null) {
            copy = original.frozenShell();
            copies.put(original, copy);
            pending.push(copy);
        }
        return copy;
    }
}
