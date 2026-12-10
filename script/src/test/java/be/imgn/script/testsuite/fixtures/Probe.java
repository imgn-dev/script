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

    /// Records `moved to (x, y, z)`: a method that takes a record mapped to `vec3`.
    public void moveTo(Position position) {
        received.add("moved to " + text(position));
    }

    /// Records `aimed at (x, y, z)`, or `aimed at nothing` for `null`: a method that takes a nullable record, an
    /// `Option<vec3>` to scripts.
    public void aim(@Nullable Position position) {
        received.add(position == null ? "aimed at nothing" : "aimed at " + text(position));
    }

    /// Records `aimed at (x, y, z) with n`, or `aimed at nothing with n` for `null`: one of two overloads whose
    /// first parameter has the same script type, `Option<vec3>`, which gives a script's argument its expected type.
    public void aimWith(@Nullable Position position, int strength) {
        received.add(aimText(position) + " with " + strength);
    }

    /// Records `aimed at (x, y, z) with label`, or `aimed at nothing with label` for `null`: the other overload of
    /// [#aimWith(Position, int)].
    public void aimWith(@Nullable Position position, String label) {
        received.add(aimText(position) + " with " + label);
    }

    /// Records `marked (x, y, z)`, or `marked nothing` for `null`: one of two overloads whose parameters differ in
    /// script type, so a script's argument gets no expected type from them.
    public void mark(@Nullable Position position) {
        received.add(position == null ? "marked nothing" : "marked " + text(position));
    }

    /// Records `marked number n`: the other overload of [#mark(Position)].
    public void mark(int number) {
        received.add("marked number " + number);
    }

    /// Records `placed label at (x, y, z), owned by name, heading to (x, y, z)`, with `nobody` and `nowhere` for
    /// `null`: a method that takes a record nesting records.
    public void place(Placement placement) {
        var owner = placement.owner();
        var target = placement.target();
        received.add("placed " + placement.label() + " at " + text(placement.at())
                + ", owned by " + (owner == null ? "nobody" : owner.name())
                + ", heading to " + (target == null ? "nowhere" : text(target)));
    }

    /// Records `kept value`: a method that takes a record whose constructor checks its value.
    public void keep(Strict strict) {
        received.add("kept " + strict.value());
    }

    /// Records `located (x, y, z)`: one of two overloads that differ only by records mapped to `vec3`, which no
    /// script call can choose between.
    public void locate(Position position) {
        received.add("located " + text(position));
    }

    /// Records `located (x, y, z)` of another library's position: the other overload of [#locate(Position)].
    public void locate(AltPosition position) {
        received.add("located (" + position.x() + ", " + position.y() + ", " + position.z() + ")");
    }

    /// Returns `rotation` conjugated, `(-x, -y, -z, w)`: a method that takes and returns a record mapped to `quat`.
    public Rotation turn(Rotation rotation) {
        return new Rotation(-rotation.x(), -rotation.y(), -rotation.z(), rotation.w());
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

    private static String aimText(@Nullable Position position) {
        return position == null ? "aimed at nothing" : "aimed at " + text(position);
    }

    private static String text(Position position) {
        return "(" + position.x() + ", " + position.y() + ", " + position.z() + ")";
    }
}
