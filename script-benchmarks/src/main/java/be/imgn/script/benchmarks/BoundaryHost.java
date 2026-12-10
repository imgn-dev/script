package be.imgn.script.benchmarks;

import org.jspecify.annotations.Nullable;

/// The Java side of the record benchmarks, declared on their engines: static methods that keep what they receive in
/// static fields, so that a record passed to them escapes and no compiler can leave it unallocated, and that do
/// nothing else, so that what a call allocates is the record alone.
public final class BoundaryHost {

    private static @Nullable Vec3 kept;

    private static float keptX;

    private static float keptY;

    private static float keptZ;

    private BoundaryHost() {}

    /// Keeps `position` until the next call.
    ///
    /// @param position the record to keep
    public static void keep(Vec3 position) {
        kept = position;
    }

    /// Keeps the three components until the next call: the `float` overload of [#keep(Vec3)].
    ///
    /// @param x the first component
    /// @param y the second component
    /// @param z the third component
    public static void keep(float x, float y, float z) {
        keptX = x;
        keptY = y;
        keptZ = z;
    }

    /// {@return the sum of the components the last call of [#keep(Vec3)] kept, or 0 if there was none}
    public static float keptRecordSum() {
        var position = kept;
        if (position == null) {
            return 0.0f;
        }
        return position.x() + position.y() + position.z();
    }

    /// {@return the sum of the components the last call of [#keep(float, float, float)] kept}
    public static float keptFloatSum() {
        return keptX + keptY + keptZ;
    }
}
