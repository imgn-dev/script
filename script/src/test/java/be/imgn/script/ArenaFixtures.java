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
}
