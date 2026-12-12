package be.imgn.script.benchmarks;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntUnaryOperator;

/// The Java baseline of the save benchmarks: the data of [RealisticState] in plain Java objects, written by hand
/// into a `ByteBuffer` and read back with length checks, as a game without a scripting VM would save it.
///
/// The function values are records that implement [IntUnaryOperator], since a Java lambda cannot be written by
/// hand: a game that saves its callbacks keeps them as data. Each count is checked against the bytes left before
/// anything is allocated for it, and a string's length against the bytes left, as the VM's decoder checks its own.
final class JavaState {

    private static final int INITIAL_CAPACITY = 1 << 16;

    private static final int INT_BYTES = Integer.BYTES;

    private static final int MAP_ENTRY_MINIMUM = 2 * INT_BYTES;

    // The values the scripts of RealisticState compute, so that both hold the same data.
    private static final int MAP_COUNT = 3;
    private static final int LEVELS = 50;
    private static final int FULL_HEALTH = 100;
    private static final float SPACING = 0.5f;
    private static final int ROWS = 100;
    private static final float HEIGHT = 1.5f;
    private static final float SPEED_PER_LEVEL = 0.5f;
    private static final float FALL_SPEED = -0.25f;
    private static final int DEAD_EVERY = 7;
    private static final int HOSTILE_EVERY = 3;
    private static final int REWARD_LEVELS = 40;
    private static final int REWARD_PER_LEVEL = 3;
    private static final int STOCK_CYCLE = 17;
    private static final int DEMAND_CYCLE = 5;

    private final List<Entity> entities;
    private final List<Map<String, Integer>> maps;
    private final List<Offset> callbacks;
    private final List<Listener> listeners;
    private final int progress;
    private final List<Token> tokens;
    private final int[] fillers;

    private JavaState(
            List<Entity> entities,
            List<Map<String, Integer>> maps,
            List<Offset> callbacks,
            List<Listener> listeners,
            int progress,
            List<Token> tokens,
            int[] fillers) {
        this.entities = entities;
        this.maps = maps;
        this.callbacks = callbacks;
        this.listeners = listeners;
        this.progress = progress;
        this.tokens = tokens;
        this.fillers = fillers;
    }

    /// Returns the data the scripts of [RealisticState] hold once populated.
    static JavaState populated() {
        var entities = new ArrayList<Entity>();
        for (var i = 0; i < RealisticState.ENTITIES; i++) {
            entities.add(entity(i));
        }
        var maps = new ArrayList<Map<String, Integer>>();
        for (var map = 0; map < MAP_COUNT; map++) {
            maps.add(new LinkedHashMap<>());
        }
        for (var i = 0; i < RealisticState.MAP_ENTRIES; i++) {
            var key = "item" + i;
            maps.get(0).put(key, (i % REWARD_LEVELS) * REWARD_PER_LEVEL);
            maps.get(1).put(key, i % STOCK_CYCLE);
            maps.get(2).put(key, i % DEMAND_CYCLE);
        }
        var callbacks = new ArrayList<Offset>();
        for (var i = 0; i < RealisticState.CALLBACKS; i++) {
            callbacks.add(new Offset(i + REWARD_PER_LEVEL));
        }
        var listeners = new ArrayList<Listener>();
        for (var i = 0; i < RealisticState.SUBSCRIPTIONS; i++) {
            listeners.add(new Listener(i));
        }
        var tokens = new ArrayList<Token>();
        for (var i = 0; i < RealisticState.TOKENS; i++) {
            tokens.add(new Token(i));
        }
        var fillers = new int[RealisticState.FILLERS];
        Arrays.setAll(fillers, index -> index);
        return new JavaState(entities, maps, callbacks, listeners, 0, tokens, fillers);
    }

    private static Entity entity(int i) {
        var level = i % LEVELS;
        return new Entity(
                i,
                level,
                FULL_HEALTH - level,
                i * SPACING,
                i % ROWS,
                HEIGHT,
                level * SPEED_PER_LEVEL,
                FALL_SPEED,
                i % DEAD_EVERY != 0,
                i % HOSTILE_EVERY == 0);
    }

    /// Writes the data, and returns the bytes, a new array of their exact length.
    byte[] write() {
        var output = new Output();
        output.writeCount(entities.size());
        for (var entity : entities) {
            entity.write(output);
        }
        output.writeCount(maps.size());
        for (var map : maps) {
            output.writeCount(map.size());
            for (var entry : map.entrySet()) {
                output.writeString(entry.getKey());
                output.writeInt(entry.getValue());
            }
        }
        output.writeCount(callbacks.size());
        for (var callback : callbacks) {
            output.writeInt(callback.amount());
        }
        output.writeCount(listeners.size());
        for (var listener : listeners) {
            output.writeInt(listener.weight());
        }
        output.writeInt(progress);
        output.writeCount(tokens.size());
        for (var token : tokens) {
            output.writeInt(token.id());
        }
        output.writeCount(fillers.length);
        for (var filler : fillers) {
            output.writeInt(filler);
        }
        return output.toByteArray();
    }

    /// Reads data that [#write()] wrote.
    ///
    /// @throws IllegalArgumentException if the bytes are malformed: a negative count, a count or a length larger
    ///     than the bytes left, a truncated value or bytes left over
    static JavaState read(byte[] bytes) {
        var input = new Input(bytes);
        try {
            var entities = readEntities(input);
            var maps = readMaps(input);
            var callbacks = new ArrayList<Offset>();
            for (var count = input.readCount(INT_BYTES); count > 0; count--) {
                callbacks.add(new Offset(input.buffer.getInt()));
            }
            var listeners = new ArrayList<Listener>();
            for (var count = input.readCount(INT_BYTES); count > 0; count--) {
                listeners.add(new Listener(input.buffer.getInt()));
            }
            var progress = input.buffer.getInt();
            var tokens = new ArrayList<Token>();
            for (var count = input.readCount(INT_BYTES); count > 0; count--) {
                tokens.add(new Token(input.buffer.getInt()));
            }
            var fillers = new int[input.readCount(INT_BYTES)];
            for (var index = 0; index < fillers.length; index++) {
                fillers[index] = input.buffer.getInt();
            }
            input.requireEnd();
            return new JavaState(entities, maps, callbacks, listeners, progress, tokens, fillers);
        } catch (BufferUnderflowException exception) {
            throw new IllegalArgumentException("truncated save", exception);
        }
    }

    private static List<Entity> readEntities(Input input) {
        var count = input.readCount(Entity.BYTES);
        var entities = new ArrayList<Entity>(count);
        for (var index = 0; index < count; index++) {
            entities.add(Entity.read(input));
        }
        return entities;
    }

    private static List<Map<String, Integer>> readMaps(Input input) {
        var mapCount = input.readCount(INT_BYTES);
        var maps = new ArrayList<Map<String, Integer>>(mapCount);
        for (var map = 0; map < mapCount; map++) {
            var entryCount = input.readCount(MAP_ENTRY_MINIMUM);
            var entries = LinkedHashMap.<String, Integer>newLinkedHashMap(entryCount);
            for (var entry = 0; entry < entryCount; entry++) {
                var key = input.readString();
                if (entries.put(key, input.buffer.getInt()) != null) {
                    throw new IllegalArgumentException("duplicate key '" + key + "'");
                }
            }
            maps.add(entries);
        }
        return maps;
    }

    /// The entity of the realistic state: ten scalars.
    record Entity(
            int id,
            int level,
            int health,
            float x,
            float y,
            float z,
            float vx,
            float vy,
            boolean alive,
            boolean hostile) {

        /// The bytes of one entity.
        static final int BYTES = RealisticState.ENTITY_SCALAR_BYTES;

        private void write(Output output) {
            output.writeInt(id);
            output.writeInt(level);
            output.writeInt(health);
            output.writeFloat(x);
            output.writeFloat(y);
            output.writeFloat(z);
            output.writeFloat(vx);
            output.writeFloat(vy);
            output.writeBoolean(alive);
            output.writeBoolean(hostile);
        }

        private static Entity read(Input input) {
            return new Entity(
                    input.buffer.getInt(),
                    input.buffer.getInt(),
                    input.buffer.getInt(),
                    input.buffer.getFloat(),
                    input.buffer.getFloat(),
                    input.buffer.getFloat(),
                    input.buffer.getFloat(),
                    input.buffer.getFloat(),
                    input.readBoolean(),
                    input.readBoolean());
        }
    }

    /// A callback that adds the amount it captured.
    record Offset(int amount) implements IntUnaryOperator {
        @Override
        public int applyAsInt(int operand) {
            return operand + amount;
        }
    }

    /// A subscription's handler, with the weight it captured.
    record Listener(int weight) {}

    /// A growing buffer.
    private static final class Output {

        private ByteBuffer buffer = ByteBuffer.allocate(INITIAL_CAPACITY);

        void writeInt(int value) {
            ensure(INT_BYTES);
            buffer.putInt(value);
        }

        void writeCount(int count) {
            writeInt(count);
        }

        void writeFloat(float value) {
            ensure(Float.BYTES);
            buffer.putFloat(value);
        }

        void writeBoolean(boolean value) {
            ensure(1);
            buffer.put(value ? (byte) 1 : (byte) 0);
        }

        void writeString(String value) {
            var bytes = value.getBytes(UTF_8);
            writeInt(bytes.length);
            ensure(bytes.length);
            buffer.put(bytes);
        }

        byte[] toByteArray() {
            return Arrays.copyOf(buffer.array(), buffer.position());
        }

        private void ensure(int bytes) {
            if (buffer.remaining() < bytes) {
                var larger = ByteBuffer.allocate(Math.max(buffer.capacity() * 2, buffer.position() + bytes));
                larger.put(buffer.array(), 0, buffer.position());
                buffer = larger;
            }
        }
    }

    /// A buffer read with checks.
    private static final class Input {

        private final byte[] bytes;
        private final ByteBuffer buffer;

        Input(byte[] bytes) {
            this.bytes = bytes;
            this.buffer = ByteBuffer.wrap(bytes);
        }

        int readCount(int minimumBytesPerElement) {
            var count = buffer.getInt();
            if (count < 0 || (long) count * minimumBytesPerElement > buffer.remaining()) {
                throw new IllegalArgumentException(
                        "invalid count " + count + " at byte " + (buffer.position() - INT_BYTES));
            }
            return count;
        }

        boolean readBoolean() {
            var value = buffer.get();
            if (value != 0 && value != 1) {
                throw new IllegalArgumentException("invalid boolean at byte " + (buffer.position() - 1));
            }
            return value == 1;
        }

        String readString() {
            var length = readCount(1);
            var start = buffer.position();
            buffer.position(start + length);
            return new String(bytes, start, length, UTF_8);
        }

        void requireEnd() {
            if (buffer.hasRemaining()) {
                throw new IllegalArgumentException(buffer.remaining() + " bytes left over");
            }
        }
    }
}
