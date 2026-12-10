package be.imgn.script.internal.patterns;

import be.imgn.script.internal.java.DeclaredClass;
import be.imgn.script.internal.semantics.TypeFixtures;
import be.imgn.script.internal.vm.GlobalScope;

/// Java classes for the tests of the cells of class columns (milestone 4 design 4.6): the hierarchy of the design's
/// worked example, and sealed hierarchies abstract and not, nested, and with a record that stands for a struct
/// record.
public final class CellFixtures {

    public static final DeclaredClass NAMED = declared(Named.class);
    public static final DeclaredClass ENTITY = declared(Entity.class);
    public static final DeclaredClass HERO = declared(Hero.class);
    public static final DeclaredClass MONSTER = declared(Monster.class);
    public static final DeclaredClass SHAPE = declared(Shape.class);
    public static final DeclaredClass CIRCLE = declared(Circle.class);
    public static final DeclaredClass SQUARE = declared(Square.class);
    public static final DeclaredClass TRIANGLE = declared(Triangle.class);
    public static final DeclaredClass TOKEN = declared(Token.class);
    public static final DeclaredClass COIN = declared(Coin.class);
    public static final DeclaredClass VEHICLE = declared(Vehicle.class);
    public static final DeclaredClass CAR = declared(Car.class);
    public static final DeclaredClass BOAT = declared(Boat.class);
    public static final DeclaredClass RAFT = declared(Raft.class);
    public static final DeclaredClass YACHT = declared(Yacht.class);
    public static final DeclaredClass MARKER = declared(Marker.class);
    public static final DeclaredClass FLAG = declared(Flag.class);

    private CellFixtures() {}

    /// Returns the global scope of an engine that declares every class here but [Pin], which so stands for a
    /// record declared as a struct (design 8.4).
    public static GlobalScope everyClass() {
        return TypeFixtures.scopeDeclaring(
                NAMED, ENTITY, HERO, MONSTER, SHAPE, CIRCLE, SQUARE, TRIANGLE, TOKEN, COIN, VEHICLE, CAR, BOAT, RAFT,
                YACHT, MARKER, FLAG);
    }

    /// Returns the global scope of an engine that declares [Shape], [Circle] and [Square], but not [Triangle].
    public static GlobalScope shapesWithoutTriangle() {
        return TypeFixtures.scopeDeclaring(SHAPE, CIRCLE, SQUARE);
    }

    private static DeclaredClass declared(Class<?> javaClass) {
        return new DeclaredClass(javaClass, javaClass.getSimpleName());
    }

    /// The interface of the worked example, which [Hero] does not implement and [Monster] does.
    public interface Named {}

    /// The open class of the worked example.
    public static class Entity {}

    /// A final subclass of [Entity] that does not implement [Named].
    public static final class Hero extends Entity {}

    /// A subclass of [Entity] that implements [Named].
    public static class Monster extends Entity implements Named {}

    /// A sealed interface of three final classes.
    public sealed interface Shape permits Circle, Square, Triangle {}

    /// A [Shape].
    public static final class Circle implements Shape {}

    /// A [Shape].
    public static final class Square implements Shape {}

    /// A [Shape], left undeclared by [#shapesWithoutTriangle()].
    public static final class Triangle implements Shape {}

    /// A sealed class that is not abstract: it has instances of its own.
    public static sealed class Token permits Coin {}

    /// The one subclass [Token] permits.
    public static final class Coin extends Token {}

    /// An abstract sealed class, one of whose permitted subclasses is sealed too.
    public abstract static sealed class Vehicle permits Car, Boat {}

    /// A [Vehicle].
    public static final class Car extends Vehicle {}

    /// An abstract sealed [Vehicle].
    public abstract static sealed class Boat extends Vehicle permits Raft, Yacht {}

    /// A [Boat].
    public static final class Raft extends Boat {}

    /// A [Boat].
    public static final class Yacht extends Boat {}

    /// A sealed interface that permits a declared class and an undeclared record.
    public sealed interface Marker permits Flag, Pin {}

    /// A declared [Marker].
    public static final class Flag implements Marker {}

    /// An undeclared [Marker], as a record declared as a struct is to the analysis.
    ///
    /// @param x a coordinate
    /// @param y a coordinate
    public record Pin(int x, int y) implements Marker {}
}
