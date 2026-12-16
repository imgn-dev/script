package be.imgn.script;

import static java.util.Objects.requireNonNull;

/// What a module or an entry point of a VM consumed, from the VM's creation or its last [Vm#resetTimings()], in a VM
/// of an engine built with timing ([Engine.Builder#timing(boolean)]); see [Vm#moduleTimings()] and
/// [Vm#entryPointTimings()].
///
/// @param name the module's name, or the entry point's: `function combat.update`, `initializer combat`,
///     `event entity.hit`, `callback combat.onHit`, `snippet`, `console combat`, `console` or `transaction`
/// @param calls how many times the module's code was entered, or the entry point called
/// @param nanoseconds the time spent, in nanoseconds of [System#nanoTime()]
/// @param steps the steps of the execution budget spent, in a metered engine; 0 otherwise
/// @param allocatedBytes the bytes of the allocation budget spent, in a metered engine; 0 otherwise
/// @since 0.1.0
public record Timing(String name, long calls, long nanoseconds, long steps, long allocatedBytes) {

    /// Creates the figures of a module or an entry point.
    ///
    /// @throws NullPointerException if `name` is `null`
    /// @throws IllegalArgumentException if a figure is negative
    /// @since 0.1.0
    public Timing {
        requireNonNull(name, "name");
        if (calls < 0 || nanoseconds < 0 || steps < 0 || allocatedBytes < 0) {
            throw new IllegalArgumentException("the figures of '" + name + "' must not be negative: calls " + calls
                    + ", nanoseconds " + nanoseconds + ", steps " + steps + ", allocated bytes " + allocatedBytes);
        }
    }
}
