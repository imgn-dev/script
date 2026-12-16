package be.imgn.script;

/// Java classes the tests of the host API declare: a declared class must be public, and so must the class it is
/// nested in.
public final class ArenaFixtures {

    private ArenaFixtures() {}

    /// A class the tests' engines declare.
    public static final class Hero {

        /// Creates a hero.
        public Hero() {}
    }

    /// A class the tests' engines do not declare.
    public static final class Villain {

        /// Creates a villain.
        public Villain() {}
    }

    /// A class the tests of the editor API declare, with a static field, a static method and an instance method.
    public static final class Gauge {

        /// The level of a full gauge.
        public static final int CAPACITY = 10;

        /// Creates a gauge.
        public Gauge() {}

        /// Returns the level of a full gauge.
        public static int full() {
            return CAPACITY;
        }

        /// Returns twice the level of a full gauge.
        public int doubled() {
            return CAPACITY * 2;
        }
    }
}
