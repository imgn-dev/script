package be.imgn.script.testsuite.fixtures;

import be.imgn.script.testsuite.ScriptField;

/// A mutable counter: the simplest object a script can hold, construct, change through its methods and fields, and
/// compare.
public final class Counter {

    /// The largest value [#startingAt(int)] accepts.
    public static final int LIMIT = 1000;

    /// The counter's value.
    @ScriptField
    public int value;

    /// Creates a counter holding `start`.
    public Counter(int start) {
        this.value = start;
    }

    /// Returns a counter holding `start`, which must be at most [#LIMIT].
    public static Counter startingAt(int start) {
        if (start > LIMIT) {
            throw new IllegalArgumentException("a counter starts at most at " + LIMIT + ": " + start);
        }
        return new Counter(start);
    }

    /// Adds one to the value.
    public void increment() {
        value++;
    }

    /// Adds `amount` to the value.
    public void add(int amount) {
        value += amount;
    }

    /// Adds `amount` to the value and returns this counter, so that calls can be chained.
    public Counter plus(int amount) {
        value += amount;
        return this;
    }

    /// Returns the value.
    public int get() {
        return value;
    }

    /// Returns the value as a Java `long`, which is not a script type.
    public long asLong() {
        return value;
    }
}
