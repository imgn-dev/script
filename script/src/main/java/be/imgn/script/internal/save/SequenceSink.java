package be.imgn.script.internal.save;

import be.imgn.script.internal.semantics.Type;

/// What a [SequenceWalker] reports of a sequence, in file order (FMT4): the tag column of each sum type, the
/// one byte per value of each struct without fields, and each column of scalars of a leaf type.
interface SequenceSink {

    /// Receives the tag column of `tags.length` values of a sum type, an `Option` or a `Result`.
    void tags(int[] tags);

    /// Receives `count` values of a struct without fields, or of the unit type `()`: one `0` byte each.
    void fieldlessStruct(int count);

    /// Receives the values of a leaf type `type`: scalar `slot` of `source` in each of `entries`, in order,
    /// whose paths `path` gives.
    void leaf(Type type, ScalarSource source, int slot, int[] entries, LeafPath path);
}
