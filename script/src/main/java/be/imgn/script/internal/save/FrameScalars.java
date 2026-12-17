package be.imgn.script.internal.save;

import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.layout.ScalarKind;
import be.imgn.script.internal.runtime.support.CoroutineFrame;
import be.imgn.script.internal.runtime.support.MapStorage;
import be.imgn.script.internal.semantics.CoroutineFrameLayout;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.vm.ModuleStateSchema;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// The scalars of a suspended coroutine's live set, seen as one value whose fields are the frame variables of its
/// state's live set, in variable order (milestone 10 design 6.1), or of the result an owned child holds: slot *k*
/// is the *k*-th scalar of that value's layout. A frame lays its variables' scalars out in variable order, each in
/// the array of its kind, as lowering's frame layout does; a result lays its scalars out by kind. The entry is
/// always 0.
///
/// A map loop's entry index counts removed entries, which a save does not write: its scalar is translated to its
/// ordinal among the live entries of the loop's held map, the same entry's index in the restored map (design 4.4).
final class FrameScalars implements ScalarSource {

    private final CoroutineFrame frame;
    private final boolean result;

    /// Each slot's kind.
    private final ScalarKind[] kinds;

    /// Each slot's index in the array of its kind.
    private final int[] indices;

    /// Each slot's value if it is a map loop's entry index, translated to its live ordinal; unused otherwise.
    private final int[] ordinals;

    private final boolean[] translated;

    private FrameScalars(CoroutineFrame frame, boolean result, int scalarCount) {
        this.frame = frame;
        this.result = result;
        this.kinds = new ScalarKind[scalarCount];
        this.indices = new int[scalarCount];
        this.ordinals = new int[scalarCount];
        this.translated = new boolean[scalarCount];
    }

    /// Returns the scalars of the frame variables `liveSet`, positions among the frame variables of `coroutine`,
    /// increasing, of `frame`, a suspended coroutine of that function.
    static FrameScalars liveSet(
            CoroutineFrame frame, ModuleStateSchema.Coroutine coroutine, List<Integer> liveSet, Layouts layouts) {
        var variables = coroutine.variables();
        // The first index of each variable's scalars in the arrays of each kind.
        var bases = new int[variables.size()][ScalarKind.values().length];
        var next = new int[ScalarKind.values().length];
        for (var position = 0; position < variables.size(); position++) {
            System.arraycopy(next, 0, bases[position], 0, next.length);
            for (var scalar : layouts.layoutOf(variables.get(position).type()).scalars()) {
                next[scalar.kind().position()]++;
            }
        }
        var scalarCount = 0;
        for (var position : liveSet) {
            scalarCount += layouts.layoutOf(variables.get(position).type()).scalarCount();
        }
        var scalars = new FrameScalars(frame, false, scalarCount);
        var slot = 0;
        for (var position : liveSet) {
            var variable = variables.get(position);
            var offsets = bases[position].clone();
            var first = slot;
            for (var scalar : layouts.layoutOf(variable.type()).scalars()) {
                var kind = scalar.kind();
                scalars.kinds[slot] = kind;
                scalars.indices[slot] = offsets[kind.position()]++;
                slot++;
            }
            if (variable.role() == CoroutineFrameLayout.FrameRole.ENTRY_INDEX) {
                var heldIndex = bases[variable.held()][ScalarKind.REFERENCE.position()];
                scalars.ordinals[first] = liveOrdinal(frame, scalars.indices[first], heldIndex);
                scalars.translated[first] = true;
            }
        }
        return scalars;
    }

    /// Returns the scalars of the result of type `type` that `frame`, a finished owned child, holds.
    static FrameScalars result(CoroutineFrame frame, Type type, Layouts layouts) {
        var layout = layouts.layoutOf(type);
        var scalars = new FrameScalars(frame, true, layout.scalarCount());
        var next = new int[ScalarKind.values().length];
        var slot = 0;
        for (var scalar : layout.scalars()) {
            var kind = scalar.kind();
            scalars.kinds[slot] = kind;
            scalars.indices[slot] = next[kind.position()]++;
            slot++;
        }
        return scalars;
    }

    /// Returns the ordinal among the live entries of the map in the reference slot `heldSlot` of `frame` of the
    /// entry index in its `int` slot `indexSlot`: the number of live entries before it, charged as save work.
    private static int liveOrdinal(CoroutineFrame frame, int indexSlot, int heldSlot) {
        var index = frame.intSlot(indexSlot);
        if (!(frame.heldReference(heldSlot) instanceof MapStorage map)) {
            throw new IllegalStateException("cannot save: a map loop of a coroutine holds no map");
        }
        var end = Math.min(Math.max(index, 0), map.entryCount());
        SaveWork.charge(end + 1L);
        var ordinal = 0;
        for (var entry = 0; entry < end; entry++) {
            if (map.isLive(entry)) {
                ordinal++;
            }
        }
        return ordinal;
    }

    @Override
    public int intAt(int slot, int entry) {
        requireKind(slot, ScalarKind.INT);
        if (translated[slot]) {
            return ordinals[slot];
        }
        return result ? frame.resultInt(indices[slot]) : frame.intSlot(indices[slot]);
    }

    @Override
    public boolean boolAt(int slot, int entry) {
        return intAt(slot, entry) != 0;
    }

    @Override
    public float floatAt(int slot, int entry) {
        requireKind(slot, ScalarKind.FLOAT);
        return result ? frame.resultFloat(indices[slot]) : frame.floatSlot(indices[slot]);
    }

    @Override
    public long longAt(int slot, int entry) {
        requireKind(slot, ScalarKind.LONG);
        return result ? frame.resultLong(indices[slot]) : frame.longSlot(indices[slot]);
    }

    @Override
    public @Nullable Object referenceAt(int slot, int entry) {
        requireKind(slot, ScalarKind.REFERENCE);
        return result ? frame.resultReference(indices[slot]) : frame.heldReference(indices[slot]);
    }

    private void requireKind(int slot, ScalarKind kind) {
        if (kinds[slot] != kind) {
            throw new IllegalStateException("cannot save: frame scalar " + slot + " is not of kind " + kind);
        }
    }
}
