package be.imgn.script;

import java.util.ArrayList;
import java.util.List;

/// The host functional interfaces of the test engines (milestone 6 design 5.1), through which scripts pass functions
/// to the fixture classes. They live in this package, not with the other fixtures, because a host interface must be
/// in a package its module exports to everyone, so that `MethodHandleProxies` can implement it: under Surefire, only
/// this package of the module is, the test packages being opened to the unnamed modules only. The interfaces that
/// take or return a `vec3` take the record [Spot], since a method of an exported interface cannot name a fixture
/// record.
public final class CallbackFixtures {

    private CallbackFixtures() {}

    /// A position in space, mapped to `vec3` after `Position` and `AltPosition`: the record of the interfaces
    /// that take and return a `vec3`, here for the same reason as they are.
    ///
    /// @param x the first coordinate
    /// @param y the second coordinate
    /// @param z the third coordinate
    public record Spot(float x, float y, float z) {}

    /// Maps to `fn(i32) -> bool`.
    @FunctionalInterface
    public interface IntCheck {

        /// Returns whether `value` passes the check.
        boolean test(int value);
    }

    /// Maps to `fn()`.
    @FunctionalInterface
    public interface Callback {

        /// Runs the callback.
        void run();
    }

    /// Maps to `fn(vec3)`: its method takes a record.
    @FunctionalInterface
    public interface PositionVisitor {

        /// Visits `position`.
        void visit(Spot position);
    }

    /// Maps to `fn(vec3, i32) -> vec3`: its method takes and returns records.
    @FunctionalInterface
    public interface PositionShift {

        /// Returns `position` moved by `steps`.
        Spot shift(Spot position, int steps);
    }

    /// Maps to `fn() -> string`.
    @FunctionalInterface
    public interface Producer {

        /// Returns a text.
        String get();
    }

    /// A record whose accessor throws for a negative value, as a host record may, for the exception that reaches
    /// Java from an adapter reading it.
    ///
    /// @param value the value, which [#value()] refuses when negative
    public record Brittle(int value) {

        /// Returns the value.
        ///
        /// @throws IllegalStateException if it is negative
        @Override
        public int value() {
            if (value < 0) {
                throw new IllegalStateException("a brittle record refused its value");
            }
            return value;
        }
    }

    /// Maps to `fn(Brittle) -> bool`, the engine declaring [Brittle] as a struct.
    @FunctionalInterface
    public interface BrittleCheck {

        /// Returns whether `brittle` passes the check.
        boolean test(Brittle brittle);
    }

    /// The non-public interface that declares the method of [Notice], out of the reach of the engine's runtime,
    /// which is in other packages.
    interface NoticeBase {

        /// Takes notice of `text`.
        void notice(String text);
    }

    /// Maps to `fn(string)`: a public interface whose method is inherited from the non-public [NoticeBase], as
    /// host libraries often expose one.
    @FunctionalInterface
    public interface Notice extends NoticeBase {}

    /// A class that keeps the functions scripts give it, in order, for the Java tests of conversions.
    public static final class Keeper {

        private final List<Object> kept = new ArrayList<>();

        /// Creates a keeper that keeps nothing yet.
        public Keeper() {}

        /// Keeps `callback`.
        public void keep(Callback callback) {
            kept.add(callback);
        }

        /// Keeps `check`.
        public void keepCheck(IntCheck check) {
            kept.add(check);
        }

        /// Keeps `check`.
        public void keepBrittleCheck(BrittleCheck check) {
            kept.add(check);
        }

        /// Keeps `notice`.
        public void keepNotice(Notice notice) {
            kept.add(notice);
        }

        /// Runs `callback` at once.
        public static void runNow(Callback callback) {
            callback.run();
        }

        /// Runs the first function kept, a [Callback].
        public void runFirst() {
            ((Callback) kept.getFirst()).run();
        }

        /// Returns the function kept at `index`.
        public Object at(int index) {
            return kept.get(index);
        }
    }

    /// An interface with two abstract methods, which a script function cannot implement.
    public interface TwoMethods {

        /// The first method.
        void first();

        /// The second method.
        void second();
    }
}
