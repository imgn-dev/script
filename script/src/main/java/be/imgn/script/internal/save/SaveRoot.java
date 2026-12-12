package be.imgn.script.internal.save;

import java.util.List;

/// A root of a save whose value is a sequence (milestone 7 design 4.7): a module variable or a saved host
/// variable, one value of its declared type.
///
/// @param fields the value, as one field of its type
/// @param source its cells
/// @param holder its name in paths: `combat.target`, `global player.gold`
record SaveRoot(List<SequenceWalker.Field> fields, ScalarSource source, SequencePath holder) {

    SaveRoot {
        fields = List.copyOf(fields);
    }

    /// Returns the entries of the root's sequence: one, 0.
    int[] entries() {
        return new int[1];
    }
}
