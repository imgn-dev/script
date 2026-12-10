package be.imgn.script.internal.runtime;

import java.util.function.IntSupplier;
import org.jspecify.annotations.Nullable;

/// A record whose accessor `y` first calls back into a VM, so that [ReturnRegistersTest] runs a struct-returning
/// exported function while the host bridge of another one reads its argument (milestone 4 design 8.3).
///
/// @param x the first coordinate
/// @param y the second coordinate
public record CallingBackSpot(float x, float y) {

    /// What reading `y` calls first, if anything.
    private static volatile @Nullable IntSupplier callBack;

    /// Makes reading `y` call `hook` first, or nothing for `null`.
    static void callBackOnRead(@Nullable IntSupplier hook) {
        callBack = hook;
    }

    /// Returns the second coordinate, after calling the hook of [#callBackOnRead(IntSupplier)] if there is one.
    @Override
    public float y() {
        var hook = callBack;
        if (hook != null) {
            var _ = hook.getAsInt();
        }
        return y;
    }
}
