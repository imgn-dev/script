package be.imgn.script;

import java.io.Serial;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Thrown when a save does not match the current code and the [Migration] did not resolve every [Mismatch]
/// (milestone 7 design 9.6). It is thrown once the whole save was matched, so it reports every problem at once, in
/// the matcher's order; nothing in the VM changed.
///
/// The message is `the save does not match the current code (<n> unresolved):` followed by one line per
/// mismatch, at most ten, `  - ` and its description, then `  ... and <k> more` for the others. A line whose
/// mismatch was answered with a resolution it does not accept says so: `(not accepted: rename("hp") is no answer
/// to it)`.
///
/// The report is bounded whatever the save: [#unresolved()] lists the first 1,000 mismatches, `<n>` counting
/// them all, and each description cuts the names, types, paths and reasons it shows at 200 characters
/// ([Mismatch#description()]).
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

    /// Creates the exception of `count` mismatches, of which the first are `unresolved`, each with the note of
    /// `notes` its line adds in parentheses, empty for none.
    StateMismatchException(List<Mismatch> unresolved, List<String> notes, int count) {
        super(messageOf(unresolved, notes, count));
        this.unresolved = List.copyOf(unresolved);
    }

    private static String messageOf(List<Mismatch> unresolved, List<String> notes, int count) {
        var message = new StringBuilder("the save does not match the current code (")
                .append(count)
                .append(" unresolved):");
        var listed = Math.min(unresolved.size(), LISTED);
        for (var index = 0; index < listed; index++) {
            message.append("\n  - ").append(unresolved.get(index).description());
            var note = notes.get(index);
            if (!note.isEmpty()) {
                message.append(" (").append(note).append(')');
            }
        }
        if (count > listed) {
            message.append("\n  ... and ").append(count - listed).append(" more");
        }
        return message.toString();
    }

    /// Returns the first 1,000 mismatches that resolved to `fail`, in the matcher's order: all of them but for a
    /// save that holds more.
    ///
    /// @return the mismatches, unmodifiable; empty in a deserialized exception
    /// @since 0.1.0
    public List<Mismatch> unresolved() {
        return unresolved == null ? List.of() : unresolved;
    }
}
