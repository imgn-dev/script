package be.imgn.script.internal.save.evolution;

import be.imgn.script.Migration;
import be.imgn.script.Mismatch;
import be.imgn.script.internal.ApiAccess;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/// Asks a [Migration] about each mismatch, in the matcher's order (milestone 7 design 9.5, 9.6), and keeps the
/// outcome: the mismatches resolved otherwise than by `fail`, which a successful restore reports, and those left
/// unresolved, which fail it once the whole save was matched. Of those, the first [#KEPT_UNRESOLVED] are kept for
/// the failure, the others only counted, so that a failure's report is bounded whatever the save.
///
/// An answer the mismatch does not accept counts as `fail`, and its line in the failure says so; so does an
/// accepted answer that cannot be carried out (a rename to a name the current code lacks). An exception the hook
/// throws propagates unchanged.
final class MigrationLog {

    /// The most unresolved mismatches a failure lists ([be.imgn.script.StateMismatchException#unresolved()]).
    static final int KEPT_UNRESOLVED = 1_000;

    private final Migration migration;
    private final List<Mismatch> resolved = new ArrayList<>();
    private final List<Mismatch> unresolved = new ArrayList<>();

    /// The note of each kept unresolved mismatch, empty for none.
    private final List<String> notes = new ArrayList<>();

    private int unresolvedCount;

    MigrationLog(Migration migration) {
        this.migration = migration;
    }

    /// Asks the hook about `mismatch`, which accepts the answers `accepted` besides `fail`, and returns its
    /// answer if it is one of them; otherwise records the mismatch as unresolved and returns `fail`.
    Answer ask(Mismatch mismatch, Set<Answer.Kind> accepted) {
        var resolution = migration.resolve(mismatch);
        // A host's hook may return null despite its contract; it counts as fail.
        if (resolution == null) {
            fail(mismatch, "not accepted: the migration answered null");
            return Answer.of(Answer.Kind.FAIL);
        }
        var answer = ApiAccess.factory().answerOf(resolution);
        if (answer.kind() == Answer.Kind.FAIL) {
            fail(mismatch, "");
            return answer;
        }
        if (!accepted.contains(answer.kind())) {
            fail(mismatch, "not accepted: " + answer.text() + " is no answer to it");
            return Answer.of(Answer.Kind.FAIL);
        }
        resolved.add(mismatch);
        return answer;
    }

    /// Records that `mismatch`, which [#ask(Mismatch, Set)] resolved last with `answer`, cannot be resolved that
    /// way, for `reason`: it becomes unresolved.
    void refuse(Mismatch mismatch, Answer answer, String reason) {
        resolved.remove(resolved.size() - 1);
        fail(mismatch, "not accepted: " + answer.text() + " " + reason);
    }

    private void fail(Mismatch mismatch, String note) {
        unresolvedCount++;
        if (unresolved.size() < KEPT_UNRESOLVED) {
            unresolved.add(mismatch);
            notes.add(note);
        }
    }

    /// Returns the mismatches resolved otherwise than by `fail`, in the order they were asked.
    List<Mismatch> resolved() {
        return List.copyOf(resolved);
    }

    /// Returns whether a mismatch is unresolved.
    boolean hasUnresolved() {
        return unresolvedCount > 0;
    }

    /// Returns the first [#KEPT_UNRESOLVED] mismatches left unresolved, in the order they were asked.
    List<Mismatch> unresolved() {
        return List.copyOf(unresolved);
    }

    /// Throws [be.imgn.script.StateMismatchException] if any mismatch is unresolved.
    void requireResolved() {
        if (unresolvedCount > 0) {
            throw ApiAccess.factory().newStateMismatchException(unresolved, notes, unresolvedCount);
        }
    }
}
