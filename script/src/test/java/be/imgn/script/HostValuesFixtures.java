package be.imgn.script;

import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import org.jspecify.annotations.Nullable;

/// Java types the tests of script values at the host boundary use: records declared as structs, one nested in
/// another and one holding an `i64`, a Java enum mapped to a script enum, and host interfaces whose methods take and
/// return collections, `Option`s and enums. They must be public, and so must the class they are nested in.
public final class HostValuesFixtures {

    private HostValuesFixtures() {}

    /// The combat statistics of a monster.
    public record Stats(int attack, float speed) {}

    /// A monster's definition: a struct holding an `i64` and a nested struct.
    public record MonsterDef(String name, int health, long id, Stats stats) {}

    /// The Java side of the script enum `monsters.Element`.
    public enum Element {
        FIRE,
        ICE
    }

    /// A Java enum whose constants do not match `monsters.Element`.
    public enum Weather {
        RAIN,
        SNOW
    }

    /// Returns an `Array<i32>`.
    public interface IntArraySupplier {
        int[] get();
    }

    /// Returns an `Array<i64>`.
    public interface LongArraySupplier {
        long[] get();
    }

    /// Returns an `Array<f32>`.
    public interface FloatArraySupplier {
        float[] get();
    }

    /// Returns an `Array<bool>`.
    public interface BooleanArraySupplier {
        boolean[] get();
    }

    /// Returns a `List<string>`.
    public interface StringArraySupplier {
        String[] get();
    }

    /// Returns a `List<MonsterDef>`.
    public interface MonsterArraySupplier {
        MonsterDef[] get();
    }

    /// Returns a `List<MonsterDef>`.
    public interface MonsterListSupplier {
        List<MonsterDef> get();
    }

    /// Returns a `List<List<i32>>`.
    public interface NestedArraySupplier {
        int[][] get();
    }

    /// Takes and returns a `List<i32>`.
    public interface IntListOperator {
        List<Integer> apply(List<Integer> values);
    }

    /// Sums a `List<i32>`.
    public interface IntListSummer {
        int total(List<Integer> values);
    }

    /// Counts the elements of a `List<MonsterDef>`.
    public interface MonsterCounter {
        int count(MonsterDef[] monsters);
    }

    /// Finds a monster by name, as an `Option<MonsterDef>`.
    public interface MonsterFinder {
        Optional<MonsterDef> find(String name);
    }

    /// Finds a monster by name, as an `Option<MonsterDef>`, `null` for `none`.
    public interface NullableMonsterFinder {
        @Nullable
        MonsterDef find(String name);
    }

    /// Returns an `Option<i32>`.
    public interface OptionalIntFunction {
        OptionalInt apply(int value);
    }

    /// Returns an `Option<i64>`.
    public interface OptionalLongFunction {
        OptionalLong apply(long value);
    }

    /// Takes an `Option<i32>`.
    public interface OptionalIntConsumer {
        int apply(OptionalInt value);
    }

    /// Returns the script enum `monsters.Element`.
    public interface ElementFunction {
        Element apply(int index);
    }

    /// Returns the script enum `monsters.Element` by variant name.
    public interface ElementNameFunction {
        String apply(int index);
    }

    /// Takes the script enum `monsters.Element`.
    public interface ElementConsumer {
        int apply(Element element);
    }

    /// Checks a monster name.
    public interface NameCheck {
        /// Returns a score for `name`.
        int check(String name);
    }

    /// A die that refuses a bad number of sides with the JDK's exceptions, as a host that does not depend on the
    /// library does.
    public static final class Die {

        /// Creates a die.
        public Die() {}

        /// Returns a roll of a die of `sides` sides: `sides` itself.
        ///
        /// @throws IllegalArgumentException for no side, without a message for fewer
        /// @throws NumberFormatException for one side
        /// @throws IllegalStateException for two sides
        public int roll(int sides) {
            return switch (sides) {
                case 0 -> throw new IllegalArgumentException("bound must be positive: 0");
                case 1 -> throw new NumberFormatException("one side makes no die");
                case 2 -> throw new IllegalStateException("a coin is no die");
                default -> {
                    if (sides < 0) {
                        throw new IllegalArgumentException();
                    }
                    yield sides;
                }
            };
        }
    }
}
