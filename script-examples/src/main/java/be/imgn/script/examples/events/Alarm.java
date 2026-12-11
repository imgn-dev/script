package be.imgn.script.examples.events;

/// What a script passes to [Timer#after(int, Alarm)]: a script function `fn()`, which the host calls when the timer
/// rings. The engine declares this interface, so that a script function converts to it.
@FunctionalInterface
public interface Alarm {

    /// Runs the script function the alarm was set with.
    void ring();
}
