package be.imgn.script.testsuite;

import be.imgn.script.CallbackFixtures;
import be.imgn.script.testsuite.fixtures.AltPosition;
import be.imgn.script.testsuite.fixtures.BadInputException;
import be.imgn.script.testsuite.fixtures.Beacon;
import be.imgn.script.testsuite.fixtures.Blank;
import be.imgn.script.testsuite.fixtures.Callbacks;
import be.imgn.script.testsuite.fixtures.Circle;
import be.imgn.script.testsuite.fixtures.Coin;
import be.imgn.script.testsuite.fixtures.Counter;
import be.imgn.script.testsuite.fixtures.Creature;
import be.imgn.script.testsuite.fixtures.Direction;
import be.imgn.script.testsuite.fixtures.Entity;
import be.imgn.script.testsuite.fixtures.Escapes;
import be.imgn.script.testsuite.fixtures.Failing;
import be.imgn.script.testsuite.fixtures.Faulty;
import be.imgn.script.testsuite.fixtures.Flag;
import be.imgn.script.testsuite.fixtures.GameException;
import be.imgn.script.testsuite.fixtures.GarbledException;
import be.imgn.script.testsuite.fixtures.Hero;
import be.imgn.script.testsuite.fixtures.JavaNumbers;
import be.imgn.script.testsuite.fixtures.Lever;
import be.imgn.script.testsuite.fixtures.Marker;
import be.imgn.script.testsuite.fixtures.Named;
import be.imgn.script.testsuite.fixtures.NotFoundException;
import be.imgn.script.testsuite.fixtures.Nullness;
import be.imgn.script.testsuite.fixtures.Overloads;
import be.imgn.script.testsuite.fixtures.Particle;
import be.imgn.script.testsuite.fixtures.Pin;
import be.imgn.script.testsuite.fixtures.Placement;
import be.imgn.script.testsuite.fixtures.Position;
import be.imgn.script.testsuite.fixtures.Probe;
import be.imgn.script.testsuite.fixtures.Quests;
import be.imgn.script.testsuite.fixtures.QuietException;
import be.imgn.script.testsuite.fixtures.Rotation;
import be.imgn.script.testsuite.fixtures.RuleException;
import be.imgn.script.testsuite.fixtures.Settings;
import be.imgn.script.testsuite.fixtures.Shape;
import be.imgn.script.testsuite.fixtures.Square;
import be.imgn.script.testsuite.fixtures.Stats;
import be.imgn.script.testsuite.fixtures.Strict;
import be.imgn.script.testsuite.fixtures.Strongbox;
import be.imgn.script.testsuite.fixtures.Token;
import be.imgn.script.testsuite.fixtures.Triangle;
import be.imgn.script.testsuite.fixtures.Unannotated;
import be.imgn.script.testsuite.fixtures.Villain;
import java.lang.reflect.Constructor;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.SequencedMap;
import java.util.function.DoubleUnaryOperator;
import java.util.function.LongUnaryOperator;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/// The fixture classes of the test engines (milestone 3 design 13.1), from the package
/// `be.imgn.script.testsuite.fixtures`: every test engine declares each of them, under its simple name unless a
/// `// setup: class` directive renames it, but those declared only on request, which an engine declares only when
/// such a directive names them. Every test engine also declares or maps the fixture records of [#structs()] as
/// structs (milestone 4 design 13.1), but those a `// setup: struct` or `// setup: record` directive declares
/// otherwise.
final class FixtureClasses {

    /// The fixture classes by their simple names, in the order the engines declare them.
    private static final SequencedMap<String, Class<?>> DECLARED = indexByName(List.of(
            Named.class,
            Entity.class,
            Hero.class,
            Villain.class,
            Counter.class,
            Probe.class,
            Failing.class,
            Direction.class,
            Lever.class,
            Nullness.class,
            Unannotated.class,
            Overloads.class,
            Escapes.class,
            Settings.class,
            JavaNumbers.class,
            GameException.class,
            Quests.class,
            Strongbox.class,
            Shape.class,
            Circle.class,
            Square.class,
            Token.class,
            Coin.class,
            Marker.class,
            Flag.class,
            Beacon.class,
            CallbackFixtures.IntCheck.class,
            CallbackFixtures.Callback.class,
            CallbackFixtures.PositionVisitor.class,
            CallbackFixtures.PositionShift.class,
            CallbackFixtures.Producer.class,
            CallbackFixtures.TwoMethods.class,
            LongUnaryOperator.class,
            DoubleUnaryOperator.class,
            Predicate.class,
            Creature.class,
            Callbacks.class));

    /// The fixture classes that an engine declares only when a `// setup: class` directive names them, by their
    /// simple names: [Triangle], so that the standard engine leaves a permitted subclass of the sealed [Shape]
    /// undeclared (milestone 4 design 13.1).
    private static final SequencedMap<String, Class<?>> ON_REQUEST = indexByName(List.of(Triangle.class));

    /// The fixture records that every engine declares or maps as structs, in the order it declares them: [Position]
    /// before [AltPosition], so that it is the primary record of `vec3` (milestone 4 design 8.3).
    private static final List<StructDirective> STRUCTS = List.of(
            StructDirective.mapping(Position.class, "vec3"),
            StructDirective.mapping(AltPosition.class, "vec3"),
            StructDirective.mapping(CallbackFixtures.Spot.class, "vec3"),
            StructDirective.mapping(Rotation.class, "quat"),
            StructDirective.struct(Stats.class),
            StructDirective.struct(Placement.class),
            StructDirective.struct(Strict.class),
            StructDirective.struct(Pin.class),
            StructDirective.struct(Faulty.class),
            StructDirective.struct(Particle.class),
            StructDirective.struct(Blank.class));

    /// The fixture classes, declared by default or on request, by their simple names.
    private static final SequencedMap<String, Class<?>> CLASSES = allOf(DECLARED, ON_REQUEST);

    /// Every fixture class and record, by its simple name: the index of the suite README.
    private static final SequencedMap<String, Class<?>> ALL = allOf(
            CLASSES,
            indexByName(STRUCTS.stream().<Class<?>>map(StructDirective::record).toList()));

    /// The exception classes of the fixture package that `map` options name, by their simple names (milestone 3
    /// design 6.2): the declared [GameException] and the undeclared others.
    private static final SequencedMap<String, Class<?>> EXCEPTIONS = indexByName(List.of(
            GameException.class,
            NotFoundException.class,
            RuleException.class,
            BadInputException.class,
            QuietException.class,
            GarbledException.class));

    private FixtureClasses() {}

    /// Returns every fixture class and record by its simple name: the classes in the order the engines declare them,
    /// those declared only on request last, then the records declared or mapped as structs.
    static SequencedMap<String, Class<?>> byName() {
        return ALL;
    }

    /// Returns the fixture classes by their simple names, in the order the engines declare them, those declared
    /// only on request last.
    static SequencedMap<String, Class<?>> classes() {
        return CLASSES;
    }

    /// Returns the standard declarations of the fixture records as structs, in the order the engines make them.
    static List<StructDirective> structs() {
        return STRUCTS;
    }

    /// Returns the fixture record named `simpleName` that the engines declare or map as a struct, or `null`.
    static @Nullable Class<? extends Record> structRecord(String simpleName) {
        for (var struct : STRUCTS) {
            if (struct.record().getSimpleName().equals(simpleName)) {
                return struct.record();
            }
        }
        return null;
    }

    /// Returns the fixture classes whose objects scripts may hold in VM state, which every engine saves with
    /// [FixtureCodec] (milestone 7 design 16.6): those of the fixture package but its enums, whose constants
    /// save by name, in the order the engines declare them. The interfaces of host functions are left out, so
    /// that a proxy of a script function in VM state has no codec, as in a game (design K7).
    static List<Class<?>> codecClasses() {
        return CLASSES.values().stream()
                .filter(fixture -> fixture.getPackage().equals(Named.class.getPackage()))
                .filter(fixture -> !fixture.isEnum())
                .toList();
    }

    /// Returns whether an engine declares `fixture` only when a `// setup: class` directive names it.
    static boolean isOnRequest(Class<?> fixture) {
        return ON_REQUEST.containsValue(fixture);
    }

    /// Returns the exception classes `map` options name, by their simple names.
    static SequencedMap<String, Class<?>> exceptionsByName() {
        return EXCEPTIONS;
    }

    /// Returns the public constructor of `fixture` whose parameters take `arguments`, boxed literals of `i32`,
    /// `f32`, `bool` and `string`, in order.
    ///
    /// @throws TestScriptException if there is none
    static Constructor<?> constructorFor(Class<?> fixture, List<Object> arguments, int line) {
        var parameterTypes =
                arguments.stream().map(FixtureClasses::parameterTypeOf).toArray(Class<?>[]::new);
        try {
            return fixture.getConstructor(parameterTypes);
        } catch (NoSuchMethodException _) {
            var argumentTypes =
                    arguments.stream().map(FixtureClasses::scriptTypeNameOf).collect(Collectors.joining(", "));
            throw new TestScriptException("line " + line + ": the fixture class " + fixture.getSimpleName()
                    + " has no public constructor taking (" + argumentTypes + ")");
        }
    }

    /// Returns the JVM type of a constructor parameter that takes the boxed literal `argument`.
    private static Class<?> parameterTypeOf(Object argument) {
        return switch (argument) {
            case Integer _ -> int.class;
            case Float _ -> float.class;
            case Boolean _ -> boolean.class;
            default -> argument.getClass();
        };
    }

    private static String scriptTypeNameOf(Object argument) {
        return switch (argument) {
            case Integer _ -> "i32";
            case Float _ -> "f32";
            case Boolean _ -> "bool";
            default -> "string";
        };
    }

    private static SequencedMap<String, Class<?>> allOf(
            SequencedMap<String, Class<?>> first, SequencedMap<String, Class<?>> second) {
        var all = new LinkedHashMap<String, Class<?>>(first);
        all.putAll(second);
        return Collections.unmodifiableSequencedMap(all);
    }

    private static SequencedMap<String, Class<?>> indexByName(List<Class<?>> classes) {
        var byName = new LinkedHashMap<String, Class<?>>();
        classes.forEach(fixture -> byName.put(fixture.getSimpleName(), fixture));
        return Collections.unmodifiableSequencedMap(byName);
    }
}
