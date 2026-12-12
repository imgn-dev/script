package be.imgn.script;

import static java.util.Objects.requireNonNull;

import be.imgn.script.CallbackFixtures.IntCheck;
import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import org.jspecify.annotations.Nullable;

/// The Java types the save tests declare on their engines: public, in an exported package, since script class
/// loaders reach them.
public final class SaveFixtures {

    private SaveFixtures() {}

    /// A host function that returns a `float`.
    @FunctionalInterface
    public interface FloatSource {
        /// Returns the float.
        float get();
    }

    /// A host function that returns a string.
    @FunctionalInterface
    public interface TextSource {
        /// Returns the string.
        String get();
    }

    /// A host function that returns an [Item].
    @FunctionalInterface
    public interface ItemSource {
        /// Returns the item `id`.
        Item get(int id);
    }

    /// A record declared as a struct, for a struct host variable.
    ///
    /// @param hp hit points
    /// @param speed speed
    public record Stats(int hp, float speed) {}

    /// A record declared as a struct with a field of a Java type, for a host variable whose value the host
    /// binds and a save does not hold.
    ///
    /// @param item the item
    /// @param count how many
    public record Equipment(Item item, int count) {}

    /// A struct without fields: each of its values saves as one `0` byte.
    public record Marker() {}

    /// A direction, declared as a class: its constants save by name, without a codec.
    public enum Direction {
        /// Up.
        NORTH,
        /// Down.
        SOUTH
    }

    /// An item of the host's world, saved by its codec as its id.
    public static final class Item {

        private final int id;

        /// Creates the item `id`.
        public Item(int id) {
            this.id = id;
        }

        /// Returns the item's id.
        public int id() {
            return id;
        }
    }

    /// A monster of the host's world, which no codec saves.
    public static final class Monster {

        private final int hp;

        /// Creates a monster of `hp` hit points.
        public Monster(int hp) {
            this.hp = hp;
        }

        /// Returns the monster's hit points.
        public int hp() {
            return hp;
        }
    }

    /// A host function that returns a [Monster].
    @FunctionalInterface
    public interface MonsterSource {
        /// Returns a monster of `hp` hit points.
        Monster get(int hp);
    }

    /// A box for a check a script gives the host, and gives back: the proxy of a script function.
    public static final class CheckBox {

        private @Nullable IntCheck check;

        /// Creates an empty box.
        public CheckBox() {}

        /// Keeps `given`.
        public void put(IntCheck given) {
            check = given;
        }

        /// Returns the check kept last.
        public IntCheck get() {
            return requireNonNull(check, "check");
        }
    }

    /// A class at the root of a hierarchy, for the choice of a codec by supertype (K4).
    public static class Base {

        /// Creates a base.
        public Base() {}
    }

    /// A subclass of [Base].
    public static class Derived extends Base {

        /// Creates a derived object.
        public Derived() {}
    }

    /// A subclass of [Derived].
    public static final class Leaf extends Derived {

        /// Creates a leaf.
        public Leaf() {}
    }

    /// An interface [Named] extends.
    public interface Tagged {}

    /// An interface that extends [Tagged].
    public interface Named extends Tagged {}

    /// An interface of its own.
    public interface Ranked {}

    /// A class that implements [Named] then [Ranked], and so, breadth first, [Tagged] last.
    public static final class Badge implements Named, Ranked {

        /// Creates a badge.
        public Badge() {}
    }

    /// A subclass of [Base] that implements [Ranked].
    public static final class Hybrid extends Base implements Ranked {

        /// Creates a hybrid.
        public Hybrid() {}
    }

    /// The codec of [Item]: its id, as a big-endian `int`.
    public static final class ItemCodec implements ValueCodec<Item> {

        /// Creates the codec.
        public ItemCodec() {}

        @Override
        public void write(Item value, DataOutput output) throws IOException {
            output.writeInt(value.id());
        }

        @Override
        public Item read(DataInput input) throws IOException {
            return new Item(input.readInt());
        }
    }
}
