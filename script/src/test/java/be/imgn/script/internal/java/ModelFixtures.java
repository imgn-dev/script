package be.imgn.script.internal.java;

import be.imgn.script.testsuite.ScriptField;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

/// The classes the tests of the class model declare (milestone 3 design 2). They live in a package that holds
/// tests, which Surefire opens to every unnamed module, so that their package passes the export check.
public final class ModelFixtures {

    private ModelFixtures() {}

    /// An undeclared superclass: its members are not visible through its declared subclasses.
    public static class BaseObject {

        @ScriptField
        public int baseField;

        public void baseMethod() {}
    }

    /// An undeclared interface.
    public interface Tagged {

        String tag();
    }

    /// A declared interface, with a static method.
    public interface Named {

        String name();

        static String anonymous() {
            return "?";
        }
    }

    /// A declared class with an undeclared superclass, instance and static members of every kind.
    public static class Entity extends BaseObject {

        public static final int MAXIMUM_LEVEL = 99;

        @ScriptField
        public static int count;

        @ScriptField
        public int level;

        public Entity() {}

        public static Entity create() {
            return new Entity();
        }

        public Entity copy() {
            return new Entity();
        }

        public Number power() {
            return 1;
        }

        public void attack(Entity target) {}

        public final String describe() {
            return "entity";
        }
    }

    /// A declared subclass that overrides with covariant results, hides a field with a static one, and implements a
    /// declared and
    /// an undeclared interface; [Comparable] makes javac add a bridge method.
    public static final class Hero extends Entity implements Named, Tagged, Comparable<Hero> {

        @ScriptField
        public static int level;

        public Hero() {}

        public static Hero recruit() {
            return new Hero();
        }

        @Override
        public Hero copy() {
            return new Hero();
        }

        @Override
        public Integer power() {
            return 2;
        }

        @Override
        public String name() {
            return "hero";
        }

        @Override
        public String tag() {
            return "hero";
        }

        @Override
        public int compareTo(Hero other) {
            return 0;
        }
    }

    /// An abstract class with a public constructor, which scripts cannot call.
    public abstract static class Shape {

        public Shape() {}

        public abstract float area();
    }

    /// Members whose signatures mention forbidden types, and one that hands out any object.
    public static final class Reflective {

        @ScriptField
        public Class<?> kind = Reflective.class;

        public Class<?> type() {
            return Reflective.class;
        }

        public void load(ClassLoader loader) {}

        public Method[] methods() {
            return new Method[0];
        }

        public Object anything() {
            return Reflective.class;
        }

        public int plain() {
            return 1;
        }
    }

    /// A class whose members the declaration hides and exposes.
    public static final class Inventory {

        @ScriptField
        public int size;

        public Inventory() {}

        public Inventory(int size) {
            this.size = size;
        }

        public void add(String item) {}

        public void add(int count) {}

        public void clear() {}

        public int count() {
            return size;
        }
    }

    /// A generic container with each kind of unsafe parameter (design 2.1) and safe ones.
    public static class Box<E> {

        @ScriptField
        public E content;

        @ScriptField
        public List<String> names = List.of();

        @ScriptField
        public List<?> anything = List.of();

        public Box(E content) {
            this.content = content;
        }

        public E get() {
            return content;
        }

        public void put(E element) {}

        public void putAll(List<E> elements) {}

        public void putArray(E[] elements) {}

        public void register(List<String> registered) {}

        public void registerAll(List<String>[] registered) {}

        public void configure(Map<String, ?> settings) {}

        public void inspect(List<?> values) {}

        public <T> void set(Key<T> key, T value) {}

        public <T> void store(T value, T other) {}

        public <T> T identity(T value) {
            return value;
        }

        public <T> void log(T value) {}

        /// An inner class, whose members may mention the type variable of the class enclosing it.
        public class Slot {

            public Slot() {}

            public void fill(E element) {}

            public int capacity() {
                return 1;
            }
        }
    }

    /// A subclass of a generic container that binds its type variable.
    public static final class StringBox extends Box<String> {

        public StringBox() {
            super("");
        }
    }

    /// Methods whose type variables have bounds, unsafe ones hiding them (milestone 3 plan, amendment 36).
    public static final class Bounds<E> {

        public <T extends List<Creature>> void direct(T value) {}

        public <U extends List<String>, T extends U> void transitive(T value) {}

        public <T extends Comparable<T>> void recursive(T value) {}

        public <T extends E> void classBound(T value) {}

        public <T extends Comparable<?>> void comparable(T value) {}

        public <T extends Number> void number(T value) {}
    }

    /// The key of a typed setting.
    public static final class Key<T> {

        private final Class<T> type;

        public Key(Class<T> type) {
            this.type = type;
        }

        public T cast(Object value) {
            return type.cast(value);
        }
    }

    /// A declared class, the declared supertype of the undeclared ones below.
    public static class Creature {}

    /// A declared interface.
    public interface Walker {}

    /// A declared interface.
    public interface Swimmer {}

    /// Undeclared: a declared superclass and a declared interface.
    public static class Bird extends Creature implements Swimmer {}

    /// Undeclared: seen as `Creature`, its superclass chain coming before its interfaces.
    public static final class Duck extends Bird {}

    /// Undeclared.
    public interface Hopper extends Swimmer {}

    /// Undeclared: seen as `Walker`, an interface it names, before `Swimmer`, which `Hopper` extends.
    public static final class Frog implements Hopper, Walker {}

    /// Undeclared.
    public interface Croaker extends Walker {}

    /// Undeclared.
    public static class Amphibian implements Swimmer {}

    /// Undeclared: seen as `Swimmer`, which its superclass names, before `Walker`, which `Croaker` extends.
    public static final class Toad extends Amphibian implements Croaker {}

    /// Undeclared, without a declared supertype: opaque.
    public static final class Pebble {}

    /// A declared class whose members return undeclared types.
    public static final class Pond {

        public Duck duck() {
            return new Duck();
        }

        public Frog frog() {
            return new Frog();
        }

        public Toad toad() {
            return new Toad();
        }

        public Pebble pebble() {
            return new Pebble();
        }

        public void throwIn(Pebble pebble) {}

        public Creature[] creatures() {
            return new Creature[0];
        }

        public int[] depths() {
            return new int[0];
        }

        public Object anything() {
            return new Pebble();
        }

        public String name() {
            return "pond";
        }
    }

    /// An undeclared public class.
    public static class OpenBase {}

    /// Package-private, so script code cannot name it.
    static final class Secret extends OpenBase {}

    /// Package-private, with a declared superclass.
    static final class SecretCreature extends Creature {}

    /// A declared class whose members mention inaccessible types.
    public static final class Vault {

        @ScriptField
        public Secret kept = new Secret();

        @ScriptField
        public OpenBase open = new OpenBase();

        public Secret secret() {
            return new Secret();
        }

        public SecretCreature creature() {
            return new SecretCreature();
        }

        public Secret[] secrets() {
            return new Secret[0];
        }

        public void store(Secret secret) {}
    }

    /// A package-private superclass with public members: javac adds a public synthetic bridge of `reveal()` to its
    /// public subclass [Den], and its static field is reachable from Java through `Den`.
    abstract static class Hideout {

        public static final int COMBINATION = 1234;

        public String reveal() {
            return "revealed";
        }
    }

    /// A declared class whose superclass is package-private.
    public static final class Den extends Hideout {

        public String name() {
            return "den";
        }
    }

    /// A declared exception class whose superclasses (`Exception`, `Throwable`) are not declared.
    public static final class Mishap extends Exception {

        private static final long serialVersionUID = 1L;

        public int code() {
            return 1;
        }
    }

    /// A declared base of game exceptions.
    public static class GameException extends Exception {

        private static final long serialVersionUID = 1L;
    }

    /// A game exception.
    public static final class ParseError extends GameException {

        private static final long serialVersionUID = 1L;
    }

    /// A game exception.
    public static final class RuleError extends GameException {

        private static final long serialVersionUID = 1L;
    }

    /// A class whose methods and constructor exceptions are mapped for.
    public static final class Rules {

        public Rules() {}

        public int parse(String text) {
            return text.length();
        }

        public void check() {}
    }

    /// An undeclared generic interface: javac adds a bridge `handle(Object)` to the classes that implement it for a
    /// type argument.
    public interface Handler<T> {

        void handle(T value);
    }

    /// A declared class implementing [Handler] for [Hero]: naming `Handler.handle(Object)` names `handle(Hero)`.
    public static final class HeroHandler implements Handler<Hero> {

        public HeroHandler() {}

        @Override
        public void handle(Hero hero) {}

        public void rest() {}
    }

    /// An undeclared class passing its type variable on to [Handler].
    public abstract static class Relay<X> implements Handler<X> {}

    /// A declared class implementing [Handler] for [Hero] through [Relay].
    public static final class HeroRelay extends Relay<Hero> {

        @Override
        public void handle(Hero hero) {}
    }

    /// A declared class whose `handle(Hero)` its subclass [InheritingHandler] inherits.
    public static class HeroHandling {

        public HeroHandling() {}

        public void handle(Hero hero) {}
    }

    /// A declared class implementing [Handler] for [Hero] with the `handle(Hero)` it inherits from [HeroHandling], a
    /// class that is not generic: javac adds the bridge `handle(Object)` to this class.
    public static final class InheritingHandler extends HeroHandling implements Handler<Hero> {}

    /// A declared superclass with public fields that its subclass [Forgery] shadows.
    public static class Signpost {

        @ScriptField
        public int label;

        @ScriptField
        public int sign;

        @ScriptField
        public int direction;
    }

    /// A declared subclass whose own static fields shadow the fields of [Signpost] although they are not visible:
    /// `label` has a forbidden type, and the tests hide `sign`.
    public static final class Forgery extends Signpost {

        @ScriptField
        public static Class<?> label = Forgery.class;

        @ScriptField
        public static String sign = "forged";
    }

    /// A class with members of every access but public, none of them visible to scripts, and one public method.
    public static class Guarded {

        protected static final int PROTECTED_FIELD = 1;

        static final int PACKAGE_FIELD = 2;

        private final int privateField;

        public Guarded() {
            this(0);
        }

        protected Guarded(String text) {
            this(text.length());
        }

        Guarded(float value) {
            this((int) value);
        }

        private Guarded(int value) {
            privateField = value;
        }

        public int visible() {
            return privateMethod();
        }

        protected int protectedMethod() {
            return PROTECTED_FIELD;
        }

        int packageMethod() {
            return PACKAGE_FIELD;
        }

        private int privateMethod() {
            return privateField;
        }
    }

    /// A sealed interface that permits a declared class and a record declared as a struct (milestone 4 design 8.2).
    public sealed interface Badge permits Medal, Ribbon {}

    /// A declared [Badge].
    public static final class Medal implements Badge {}

    /// A [Badge] that is a record, declared as a struct.
    ///
    /// @param length its length
    public record Ribbon(int length) implements Badge {}

    /// A record mapped to `vec3`.
    ///
    /// @param x a coordinate
    /// @param y a coordinate
    /// @param z a coordinate
    public record Spot(float x, float y, float z) {}

    /// A declared class whose members take and return struct records, which scripts do not see yet.
    public static final class Atlas {

        /// A field of a struct record.
        @ScriptField
        public Spot home = new Spot(0, 0, 0);

        /// Creates an atlas.
        public Atlas() {}

        /// Creates an atlas at a spot.
        public Atlas(Spot home) {
            this.home = home;
        }

        /// Returns a spot.
        public Spot spot() {
            return home;
        }

        /// Takes a ribbon.
        public void pin(Ribbon ribbon) {}

        /// Returns a size.
        public int size() {
            return 1;
        }
    }
}
