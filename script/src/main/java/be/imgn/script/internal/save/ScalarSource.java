package be.imgn.script.internal.save;

import org.jspecify.annotations.Nullable;

/// Where the scalars of a sequence of values are kept (milestone 4 design 7.1): the cells of a variable, the
/// columns of a storage, or the captures of a function value. A scalar is named by its **slot**, its index
/// among the scalars of the source's layout, and a value by its **entry**: an element's or a map entry's
/// position, 0 for the one value of a variable or a function value's captures. Saves read values through it, and so
/// does the inspection of a VM (milestone 9 design 2.3).
public interface ScalarSource {

    /// Returns the `int` scalar `slot` of entry `entry`: an `i32`, a tag, read with its sign masked, or an
    /// `int` pool slot.
    int intAt(int slot, int entry);

    /// Returns the `bool` scalar `slot` of entry `entry`, kept as a `boolean` or, in an `int` pool slot or a
    /// capture, as 0 or 1.
    boolean boolAt(int slot, int entry);

    /// Returns the `float` scalar `slot` of entry `entry`.
    float floatAt(int slot, int entry);

    /// Returns the `long` scalar `slot` of entry `entry`: an `i64` or a `long` pool slot.
    long longAt(int slot, int entry);

    /// Returns the reference scalar `slot` of entry `entry`: a string, a Java object, a storage, a function
    /// value or a subscription, or `null`.
    @Nullable
    Object referenceAt(int slot, int entry);
}
