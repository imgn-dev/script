package be.imgn.script.internal.semantics;

import java.util.List;

/// The capture layout of a lambda (milestone 6 design 2.1), as lowering lays its captures out: the names of its
/// `int`, `float`, `long` and reference captures, in the order of each kind's array, which follows the order of the
/// captures and of the scalars of each, and the numbers of the counted reference captures, in increasing order.
/// The VM builds the slot's `CaptureLayout` from it.
///
/// @param intNames the names of the `int` captures: `i32`, `bool`, tags and `int` pool slots
/// @param floatNames the names of the `float` captures
/// @param longNames the names of the `long` captures: `i64` and `long` pool slots
/// @param referenceNames the names of the reference captures
/// @param countedReferences the numbers of the counted reference captures, in increasing order
public record CaptureShape(
        List<String> intNames,
        List<String> floatNames,
        List<String> longNames,
        List<String> referenceNames,
        List<Integer> countedReferences) {

    public CaptureShape {
        intNames = List.copyOf(intNames);
        floatNames = List.copyOf(floatNames);
        longNames = List.copyOf(longNames);
        referenceNames = List.copyOf(referenceNames);
        countedReferences = List.copyOf(countedReferences);
    }

    /// Creates the layout of captures without `long` ones.
    public CaptureShape(
            List<String> intNames,
            List<String> floatNames,
            List<String> referenceNames,
            List<Integer> countedReferences) {
        this(intNames, floatNames, List.of(), referenceNames, countedReferences);
    }
}
