package be.imgn.script.testsuite.fixtures;

import org.jspecify.annotations.Nullable;

/// A class whose constructor takes records (milestone 4 design 8.2): a struct that nests a `vec3` and holds a nullable
/// one, and a nullable `vec3` of its own (`Option<vec3>`), which scripts pass to `new`.
public final class Beacon {

    private final String description;

    /// Creates a beacon for `placement`, signalling towards `signal` if there is one.
    public Beacon(Placement placement, @Nullable Position signal) {
        var target = placement.target();
        this.description = "beacon for " + placement.label() + " at " + text(placement.at())
                + ", heading to " + (target == null ? "nowhere" : text(target))
                + ", signalling " + (signal == null ? "nothing" : text(signal));
    }

    /// Returns what the beacon was created with.
    public String description() {
        return description;
    }

    private static String text(Position position) {
        return "(" + position.x() + ", " + position.y() + ", " + position.z() + ")";
    }
}
