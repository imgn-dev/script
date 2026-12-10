package be.imgn.script.internal.runtime;

import org.jspecify.annotations.NullMarked;

/// A record the sandbox audit's tests declare as a struct (milestone 4 design 8.4): generated code may use its
/// canonical constructor and its accessors, and nothing else, such as its `toString` or its static factory.
///
/// @param count a count
/// @param label a label
@NullMarked
public record GadgetRecord(int count, String label) {

    /// Returns a record of `count` and an empty label.
    public static GadgetRecord of(int count) {
        return new GadgetRecord(count, "");
    }
}
