package be.imgn.script.internal.java;

/// The classes the tests of class declarations declare. They live in a package that holds tests, which Surefire opens
/// to every unnamed module, so that their package passes the export check.
public final class DeclarationFixtures {

    private final int outerValue;

    public DeclarationFixtures(int outerValue) {
        this.outerValue = outerValue;
    }

    /// A class with a constant, overloaded methods, constructors, a method returning a Java `long`, which is an
    /// `i64`, and one returning a `double`, which is not a script type.
    public static class Monster {

        public static final int MAXIMUM_HEALTH = 100;

        private int health;

        public Monster() {}

        public Monster(int health) {
            this.health = health;
        }

        public int health() {
            return health;
        }

        public void hit(int damage) {
            health -= damage;
        }

        public void hit(float damage) {
            health -= (int) damage;
        }

        public long id() {
            return health;
        }

        public double weight() {
            return health * 1.5;
        }

        public int parse(String text) {
            return Integer.parseInt(text);
        }

        int packagePrivateMethod() {
            return health;
        }
    }

    /// A subclass, inheriting the members of [Monster].
    public static final class Boss extends Monster {

        public Boss() {}

        public void roar() {}
    }

    public interface Named {

        String name();
    }

    public enum Direction {
        NORTH,
        SOUTH
    }

    public record Point(int x, int y) {}

    /// A class loader of the host: a subclass of a forbidden type.
    public static final class ModLoader extends ClassLoader {}

    public abstract static class Shape {

        public abstract float area();
    }

    /// A non-static inner class: its constructors take the outer instance.
    public final class Inner {

        public Inner() {}

        public int outerValue() {
            return outerValue;
        }
    }

    /// A class whose simple name is a predeclared name of the language.
    public static final class List {}

    public @interface Marker {}

    static final class PackagePrivate {}

    static final class Enclosing {

        /// Public, but nested in a class that is not.
        public static final class Nested {}
    }
}
