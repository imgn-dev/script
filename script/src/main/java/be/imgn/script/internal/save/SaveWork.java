package be.imgn.script.internal.save;

import be.imgn.script.internal.runtime.support.RuntimeHooks;

/// Charges the work of a save, a restore and a reload's round trip to [RuntimeHooks#SAVE_WORK] (milestone 7
/// design 5.13 "Bounded cost"): each pass whose loop the input or the saved state controls charges its trips, and
/// each string it reads, writes, hashes, compares or copies its characters, so that a test bounds the whole work by
/// the size of the save. In production no hook is installed and a charge is the test of a static field.
public final class SaveWork {

    private SaveWork() {}

    /// Charges `units` units of work.
    public static void charge(long units) {
        RuntimeHooks.reach(RuntimeHooks.SAVE_WORK, units);
    }
}
