package be.imgn.script.internal.save.evolution;

import java.util.ArrayList;
import org.jspecify.annotations.Nullable;

/// One step of a path from a holder's value to a value inside it (milestone 7 design 5.2, W2): a field
/// (`position`), a variant's field (`Some.0`, `Hit.amount`), a capture or a subscription's `handler`.
///
/// @param parent the step before it, `null` for the first
/// @param text its text, without the leading `.`
record PathStep(@Nullable PathStep parent, String text) {

    /// Returns `holder` followed by the steps up to `step`, each after a `.`.
    static String append(String holder, @Nullable PathStep step) {
        var steps = new ArrayList<String>();
        for (var current = step; current != null; current = current.parent()) {
            steps.add(current.text());
        }
        var path = new StringBuilder(holder);
        for (var index = steps.size() - 1; index >= 0; index--) {
            path.append('.').append(steps.get(index));
        }
        return path.toString();
    }
}
