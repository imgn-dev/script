package be.imgn.script.testsuite.fixtures;

import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Records what Java received from a script, in order, so that a test can print it; and gives scripts records
/// declared or mapped as structs (milestone 4 design 8.2), some of them broken.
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

    /// Records `moved to (x, y, z)`: a method that takes a record, which scripts cannot pass yet.
    public void moveTo(Position position) {
        received.add("moved to (" + position.x() + ", " + position.y() + ", " + position.z() + ")");
    }

    /// Returns the position `(1, 2, 3)`.
    public Position position() {
        return new Position(1, 2, 3);
    }

    /// Returns `null`, though its result is non-null.
    @SuppressWarnings("NullAway")
    public Position brokenPosition() {
        return null;
    }

    /// Returns the position `(4, 5, 6)` if `present`, else `null`.
    public @Nullable Position maybePosition(boolean present) {
        return present ? new Position(4, 5, 6) : null;
    }

    /// Returns a placement labelled `tower`, at `(1, 2, 3)`, owned by a hero named `Aria` and heading to
    /// `(0, 1, 0)`.
    public Placement placement() {
        return new Placement("tower", new Position(1, 2, 3), new Hero("Aria"), new Position(0, 1, 0));
    }

    /// Returns a placement whose non-null position `at` is `null`.
    @SuppressWarnings("NullAway")
    public Placement brokenPlacement() {
        return new Placement("nowhere", null, null, null);
    }

    /// Returns the rotation `(0, 0, 0.6, 0.8)`, a record mapped to `quat`.
    public Rotation rotation() {
        return new Rotation(0, 0, 0.6f, 0.8f);
    }

    /// Returns the statistics `(10, 5)`.
    public Stats stats() {
        return new Stats(10, 5);
    }

    /// Returns the position `(1, 2, 3)` for a name that is not empty.
    ///
    /// @throws NotFoundException if `name` is empty
    public Position findPosition(String name) {
        if (name.isEmpty()) {
            throw new NotFoundException("a position has a name");
        }
        return new Position(1, 2, 3);
    }

    /// Returns a [Faulty] record, whose accessor throws.
    public Faulty faulty() {
        return new Faulty(1);
    }
}
