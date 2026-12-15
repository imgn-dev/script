package be.imgn.script;

import java.util.ArrayList;
import java.util.List;

/// The host types of [TransactionTest], and of [VmSizeOracleTest]: what Java keeps of a VM's functions, which a
/// transaction does not undo.
public final class TransactionFixtures {

    private TransactionFixtures() {}

    /// Maps to `fn()`.
    @FunctionalInterface
    public interface Action {

        /// Runs the function.
        void run();
    }

    /// A class that keeps the functions scripts give it, in order, and runs them when Java asks: Java state, which a
    /// host whose transaction rolled back trims itself.
    public static final class Stash {

        private final List<Action> kept = new ArrayList<>();

        /// Creates a stash that keeps nothing yet.
        public Stash() {}

        /// Keeps `action`.
        public void keep(Action action) {
            kept.add(action);
        }

        /// Returns how many functions it keeps.
        public int size() {
            return kept.size();
        }

        /// Runs the function kept at `index`.
        public void run(int index) {
            kept.get(index).run();
        }

        /// Forgets the functions kept after the first `size`.
        public void trim(int size) {
            kept.subList(size, kept.size()).clear();
        }
    }
}
