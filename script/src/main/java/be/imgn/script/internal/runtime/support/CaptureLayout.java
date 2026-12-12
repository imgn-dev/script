package be.imgn.script.internal.runtime.support;

import java.util.Arrays;
import java.util.List;

/// The captures of the values of one function slot (milestone 6 design 2.1): the names of its `int`, `float`
/// and reference captures, in the order of each kind's array, and which reference captures are **counted**,
/// holding a collection or a function value (design F1). A function value built on a layout with no counted
/// capture is immortal (F3). Immutable.
public final class CaptureLayout {

    private final List<String> intNames;
    private final List<String> floatNames;
    private final List<String> referenceNames;

    /// The numbers of the counted reference captures, in increasing order.
    private final int[] countedReferences;

    /// Creates the layout of captures with these names, the counted reference captures being
    /// `countedReferences`.
    ///
    /// @param intNames the names of the captures held in the `int[]`: `i32`, `bool`, tags and `int` pool slots
    /// @param floatNames the names of the captures held in the `float[]`
    /// @param referenceNames the names of the captures held in the `Object[]`
    /// @param countedReferences the numbers of the counted reference captures, in increasing order
    /// @throws IllegalArgumentException if a number of `countedReferences` is not a reference capture's, or the
    ///     numbers are not in increasing order
    public CaptureLayout(
            List<String> intNames, List<String> floatNames, List<String> referenceNames, int... countedReferences) {
        var previous = -1;
        for (var number : countedReferences) {
            if (number <= previous || number >= referenceNames.size()) {
                throw new IllegalArgumentException(
                        "the counted reference captures must be increasing numbers of ".concat("reference captures"));
            }
            previous = number;
        }
        this.intNames = List.copyOf(intNames);
        this.floatNames = List.copyOf(floatNames);
        this.referenceNames = List.copyOf(referenceNames);
        this.countedReferences = countedReferences.clone();
    }

    /// Returns the layout of a function without captures: a named function, a capture-free lambda or a path.
    public static CaptureLayout none() {
        return new CaptureLayout(List.of(), List.of(), List.of());
    }

    public int intCount() {
        return intNames.size();
    }

    public int floatCount() {
        return floatNames.size();
    }

    public int referenceCount() {
        return referenceNames.size();
    }

    /// Returns whether the layout has no capture at all.
    public boolean isEmpty() {
        return intNames.isEmpty() && floatNames.isEmpty() && referenceNames.isEmpty();
    }

    /// Returns whether `other` lays captures out exactly as this layout does: the same names in each kind's array
    /// and the same counted reference captures. For the runtime.
    public boolean sameAs(CaptureLayout other) {
        return intNames.equals(other.intNames)
                && floatNames.equals(other.floatNames)
                && referenceNames.equals(other.referenceNames)
                && Arrays.equals(countedReferences, other.countedReferences);
    }

    /// Returns whether the values of this layout are counted, mortal ones: whether a reference capture is
    /// counted.
    public boolean hasCountedCaptures() {
        return countedReferences.length > 0;
    }

    /// Returns the number of counted reference captures.
    public int countedReferenceCount() {
        return countedReferences.length;
    }

    /// Returns the number, among the reference captures, of the `index`-th counted one.
    public int countedReference(int index) {
        return countedReferences[index];
    }

    public String intName(int capture) {
        return intNames.get(capture);
    }

    public String floatName(int capture) {
        return floatNames.get(capture);
    }

    public String referenceName(int capture) {
        return referenceNames.get(capture);
    }
}
