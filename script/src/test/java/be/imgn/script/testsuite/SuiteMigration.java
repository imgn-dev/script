package be.imgn.script.testsuite;

import be.imgn.script.Migration;
import be.imgn.script.Mismatch;
import be.imgn.script.Resolution;
import java.util.ArrayList;
import java.util.List;

/// The migration of the test host's restores (milestone 7 design 16.6): each mismatch takes the resolution of
/// the first `// setup: migration` answer performed so far that names it, else [Migration#DEFAULT]'s.
final class SuiteMigration implements Migration {

    private final List<MigrationAnswer> answers = new ArrayList<>();

    /// Adds `answer`, which a `// setup: migration` directive gives.
    void add(MigrationAnswer answer) {
        answers.add(answer);
    }

    @Override
    public Resolution resolve(Mismatch mismatch) {
        for (var answer : answers) {
            var resolution = answer.answer(mismatch);
            if (resolution != null) {
                return resolution;
            }
        }
        return Migration.DEFAULT.resolve(mismatch);
    }
}
