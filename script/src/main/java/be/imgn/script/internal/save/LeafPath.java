package be.imgn.script.internal.save;

import java.util.ArrayList;
import org.jspecify.annotations.Nullable;

/// The path of the values of one leaf of a sequence (milestone 7 design 5.2, W2): its holder's path for an
/// entry, then the field and variant steps from the sequence's type to the leaf, `.position.x`, `.Some.0`.
/// Computed only when a message needs it.
final class LeafPath {

    private final SequencePath holder;
    private final @Nullable Step step;

    LeafPath(SequencePath holder, @Nullable Step step) {
        this.holder = holder;
        this.step = step;
    }

    /// Returns the path of the value of entry `entry`.
    String of(int entry) {
        var steps = new ArrayList<String>();
        for (var current = step; current != null; current = current.parent()) {
            steps.add(current.text());
        }
        var path = new StringBuilder(holder.holderPath(entry));
        for (var index = steps.size() - 1; index >= 0; index--) {
            path.append('.').append(steps.get(index));
        }
        return path.toString();
    }

    /// One step from a type to a field inside it: `position`, `Some.0`, `Hit.amount`.
    ///
    /// @param parent the step before it, `null` for the first
    /// @param text its text, without the leading `.`
    record Step(@Nullable Step parent, String text) {}
}
