package be.imgn.script.testsuite.fixtures;

import java.util.ArrayList;
import java.util.List;

/// Records what Java received from a script, in order, so that a test can print it.
public final class Probe {

    private final List<String> received = new ArrayList<>();

    /// Creates a probe that has received nothing.
    public Probe() {}

    /// Records `text`.
    public void receive(String text) {
        received.add(text);
    }

    /// Records `first` and `second` as one entry, `first+second`: the order in which a call received them.
    public void receiveBoth(String first, String second) {
        received.add(first + "+" + second);
    }

    /// Records the text form of `value`, any object, as Java's `String.valueOf` gives it.
    public void receiveAny(Object value) {
        received.add(String.valueOf(value));
    }

    /// Returns what the probe received, in order, separated by `, `; empty if nothing.
    public String received() {
        return String.join(", ", received);
    }
}
