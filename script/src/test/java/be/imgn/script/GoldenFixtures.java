package be.imgn.script;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.List;

/// The Java types of the fixed engine of [GoldenSaveTest]: public, in an exported package, since script class
/// loaders reach them. Changing any of them changes the golden saves.
public final class GoldenFixtures {

    /// The monsters of the host's world, by id: the objects the codec `monster` writes as their ids.
    public static final List<Monster> WORLD = List.of(new Monster(0, "slime"), new Monster(1, "orc"));

    private GoldenFixtures() {}

    /// A monster of the host's world, declared as a class and saved by its id.
    public static final class Monster {

        private final int id;
        private final String name;

        Monster(int id, String name) {
            this.id = id;
            this.name = name;
        }

        /// Returns the monster's id.
        public int id() {
            return id;
        }

        /// Returns the monster's name.
        public String name() {
            return name;
        }

        /// Returns a new rune of `text`, which scripts see as an opaque value, since [Rune] is not declared.
        public Rune mark(String text) {
            return new Rune(text);
        }

        /// Returns the text of `rune`, a [Rune] scripts hold as an opaque value.
        public static String inscription(Object rune) {
            return ((Rune) rune).text();
        }

        /// Runs `callback` once, as Java does with a script function it gets: the function is frozen first.
        public static void runNow(CallbackFixtures.Callback callback) {
            callback.run();
        }
    }

    /// A rune, a class the engine does not declare, so scripts hold its objects as opaque values, saved by the
    /// codec `rune` as their text.
    public static final class Rune {

        private final String text;

        /// Creates the rune `text`.
        public Rune(String text) {
            this.text = text;
        }

        /// Returns the rune's text.
        public String text() {
            return text;
        }
    }

    /// A mood, a declared enum: its constants save by name, without a codec.
    public enum Mood {
        /// Calm.
        CALM,
        /// Angry.
        ANGRY
    }

    /// The element of the host array `particles`, declared as the struct `Particle`.
    ///
    /// @param x the position
    /// @param alive whether it lives
    public record Particle(float x, boolean alive) {}

    /// The host function `monster(i32) -> Monster`.
    @FunctionalInterface
    public interface MonsterSource {
        /// Returns the monster `id` of the world.
        Monster get(int id);
    }

    /// Writes a monster as its id, and reads it back from [#WORLD].
    static final class MonsterCodec implements ValueCodec<Monster> {

        @Override
        public void write(Monster value, DataOutput output) throws IOException {
            output.writeInt(value.id());
        }

        @Override
        public Monster read(DataInput input) throws IOException {
            var id = input.readInt();
            if (id < 0 || id >= WORLD.size()) {
                throw new IOException("no monster " + id);
            }
            return WORLD.get(id);
        }
    }

    /// Writes a rune as its text, and reads it back as a new rune.
    static final class RuneCodec implements ValueCodec<Rune> {

        @Override
        public void write(Rune value, DataOutput output) throws IOException {
            output.writeUTF(value.text());
        }

        @Override
        public Rune read(DataInput input) throws IOException {
            return new Rune(input.readUTF());
        }
    }
}
