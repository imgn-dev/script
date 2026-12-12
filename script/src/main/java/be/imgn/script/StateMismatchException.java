package be.imgn.script;

import java.io.Serial;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Thrown when a save does not match the current code and the [Migration] did not resolve every [Mismatch]
/// (milestone 7 design 9.6). It is thrown once the whole save was matched, so it lists every problem at once, in
/// the matcher's order; nothing in the VM changed.
///
/// The message is `the save does not match the current code (<n> unresolved):` followed by one line per
/// mismatch, at most ten, `  - ` and its description, then `  ... and <k> more` for the others. A line whose
/// mismatch was answered with a resolution it does not accept says so: `(not accepted: rename("hp") is no answer
/// to it)`.
///
/// @since 0.1.0
public final class StateMismatchException extends IllegalStateException {

    @Serial
    private static final long serialVersionUID = 1L;

    /// The most mismatches the message lists.
    private static final int LISTED = 10;

    /// The mismatches. Records are not serializable, so the field is transient, and `null` in a deserialized
    /// exception.
    private final transient @Nullable List<Mismatch> unresolved;

    /// Creates the exception of `unresolved`, whose lines in the message are `lines`, one per mismatch.
    StateMismatchException(List<Mismatch> unresolved, List<String> lines) {
        super(messageOf(lines));
        this.unresolved = List.copyOf(unresolved);
    }

    private static String messageOf(List<String> lines) {
        var message = new StringBuilder("the save does not match the current code (")
                .append(lines.size())
                .append(" unresolved):");
        for (var index = 0; index < Math.min(lines.size(), LISTED); index++) {
            message.append("\n  - ").append(lines.get(index));
        }
        if (lines.size() > LISTED) {
            message.append("\n  ... and ").append(lines.size() - LISTED).append(" more");
        }
        return message.toString();
    }

    /// Returns the mismatches that resolved to `fail`, in the matcher's order.
    ///
    /// @return the mismatches, unmodifiable; empty in a deserialized exception
    /// @since 0.1.0
    public List<Mismatch> unresolved() {
        return unresolved == null ? List.of() : unresolved;
    }
}
