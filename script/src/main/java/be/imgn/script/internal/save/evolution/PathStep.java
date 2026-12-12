package be.imgn.script.internal.save.evolution;

import be.imgn.script.internal.save.BoundedText;
import java.util.ArrayList;
import org.jspecify.annotations.Nullable;

/// One step of a path from a holder's value to a value inside it (milestone 7 design 5.2, W2): a field
/// (`position`), a variant's field (`Some.0`, `Hit.amount`), a capture or a subscription's `handler`. A step keeps
/// the names it is made of, the save's own strings, and joins them only when a message needs its text, so that
/// making a step costs the same whatever the names' lengths.
///
/// @param parent the step before it, `null` for the first
/// @param variant the variant whose field it is, `null` for a struct's field, a capture or a handler
/// @param name the field's, the capture's or `handler`
record PathStep(@Nullable PathStep parent, @Nullable String variant, String name) {

    /// Creates the step of a struct's field, a capture or a handler, `name`.
    PathStep(@Nullable PathStep parent, String name) {
        this(parent, null, name);
    }

    /// Appends the steps up to `step` to `path`, each after a `.`.
    static void appendSteps(BoundedText path, @Nullable PathStep step) {
        var steps = new ArrayList<PathStep>();
        for (var current = step; current != null; current = current.parent()) {
            steps.add(current);
        }
        for (var index = steps.size() - 1; index >= 0; index--) {
            if (path.isFull()) {
                path.markCut();
                return;
            }
            var current = steps.get(index);
            path.append('.');
            var variant = current.variant();
            if (variant != null) {
                path.append(variant).append('.');
            }
            path.append(current.name());
        }
    }
}
