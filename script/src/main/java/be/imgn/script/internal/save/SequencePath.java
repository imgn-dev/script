package be.imgn.script.internal.save;

/// How a save's messages name the value of an entry of a sequence's holder, before the fields and variants
/// inside it (milestone 7 design 5.2, W2): `combat.target` for a variable, `combat.groups[3]` for an element,
/// `combat.byName["a"]` for a map's value.
@FunctionalInterface
interface SequencePath {

    /// Returns the path of the value of entry `entry`.
    String holderPath(int entry);
}
