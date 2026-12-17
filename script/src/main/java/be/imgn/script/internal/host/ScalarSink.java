package be.imgn.script.internal.host;

import org.jspecify.annotations.Nullable;

/// Where the scalars of a sequence of values are written, as a [be.imgn.script.internal.save.ScalarSource]
/// reads them: the boxed scalars of a call's arguments, or the columns of a new storage. A scalar is named by
/// its slot, a value by its entry.
interface ScalarSink {

    /// Writes the `int` scalar `slot` of entry `entry`: an `i32`, a tag, or an `int` pool slot.
    void setInt(int slot, int entry, int value);

    /// Writes the `bool` scalar `slot` of entry `entry`.
    void setBool(int slot, int entry, boolean value);

    /// Writes the `float` scalar `slot` of entry `entry`.
    void setFloat(int slot, int entry, float value);

    /// Writes the `long` scalar `slot` of entry `entry`.
    void setLong(int slot, int entry, long value);

    /// Writes the reference scalar `slot` of entry `entry`.
    void setReference(int slot, int entry, @Nullable Object value);
}
