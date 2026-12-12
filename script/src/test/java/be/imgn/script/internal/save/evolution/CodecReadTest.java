package be.imgn.script.internal.save.evolution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.Engine;
import be.imgn.script.Migration;
import be.imgn.script.Mismatch;
import be.imgn.script.Resolution;
import be.imgn.script.SaveFixtures;
import be.imgn.script.StateMismatchException;
import be.imgn.script.ValueCodec;
import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/// K2 (milestone 7 design 8.1, R2-m5, R2-m9): a codec's `read` must consume exactly its bytes and return a non-null
/// instance of its class; each way it fails is a [Mismatch.ValueRejected] at the value's path, which the hook may
/// answer with a replacement. The save here holds `item(7)`, which the codec `item` wrote as one `int`.
class CodecReadTest {

    private static final String MODULE = "m: var it = item(7);";
    private static final String REJECTED =
            "the save does not match the current code (1 unresolved):\n" + "  - the value at 'm.it' was rejected: ";
    private static final int SAVED_ID = 7;

    private final byte[] bytes = Evolution.save(Evolution.engine(), MODULE);

    private static Engine engineWith(ValueCodec<SaveFixtures.Item> codec) {
        return Engine.builder()
                .declareClass(SaveFixtures.Item.class)
                .declareCodec("item", SaveFixtures.Item.class, codec)
                .defineFunction("item", SaveFixtures.ItemSource.class, SaveFixtures.Item::new)
                .build();
    }

    private DetachedState decode(ValueCodec<SaveFixtures.Item> codec, Migration migration) {
        return Evolution.decode(engineWith(codec), bytes, migration, MODULE);
    }

    private void assertRejected(ValueCodec<SaveFixtures.Item> codec, String reason) {
        var asked = new ArrayList<Mismatch>();
        assertThatThrownBy(() -> decode(codec, mismatch -> {
                    asked.add(mismatch);
                    return Resolution.fail();
                }))
                .isInstanceOf(StateMismatchException.class)
                .hasMessage(REJECTED + reason);
        assertThat(asked).hasSize(1);
        var rejected = (Mismatch.ValueRejected) asked.getFirst();
        assertThat(rejected.path()).isEqualTo("m.it");
        assertThat(rejected.reason()).isEqualTo(reason);
    }

    private static Object idOf(DetachedState state) {
        var value = (SaveFixtures.Item)
                state.modules().getFirst().variables().getFirst().scalars()[0];
        return value.id();
    }

    @Test
    void aCodecThatReadsItsBytesExactlyGivesItsValue() {
        var state = decode(new ReadingCodec(input -> new SaveFixtures.Item(input.readInt())), Migration.DEFAULT);

        assertThat(idOf(state)).isEqualTo(SAVED_ID);
    }

    @Test
    void leftoverBytesAreAValueRejected() {
        assertRejected(
                new ReadingCodec(input -> new SaveFixtures.Item(input.readByte())),
                "the codec left 3 of its bytes unread");
    }

    @Test
    void aReadPastTheEndIsAValueRejected() {
        assertRejected(
                new ReadingCodec(input -> new SaveFixtures.Item((int) input.readLong())),
                "the codec read past the end of its bytes");
    }

    @Test
    @SuppressWarnings("NullAway")
    void aNullValueIsAValueRejected() {
        assertRejected(
                new ReadingCodec(input -> {
                    input.readInt();
                    return null;
                }),
                "the codec returned null");
    }

    @Test
    void aValueOfAnotherClassIsAValueRejected() {
        var codec = (ItemCodec) Proxy.newProxyInstance(
                ItemCodec.class.getClassLoader(), new Class<?>[] {ItemCodec.class}, (_, _, arguments) -> {
                    ((DataInput) arguments[0]).readInt();
                    return "text";
                });

        assertRejected(codec, "the codec returned a java.lang.String, not a " + SaveFixtures.Item.class.getName());
    }

    @Test
    void aThrowingCodecIsAValueRejected() {
        assertRejected(
                new ReadingCodec(_ -> {
                    throw new IllegalStateException("broken");
                }),
                "the codec threw java.lang.IllegalStateException: broken");
    }

    @Test
    void aRejectedValueMayBeReplaced() {
        var replacement = new SaveFixtures.Item(3);

        var state = decode(
                new ReadingCodec(input -> new SaveFixtures.Item((int) input.readLong())),
                _ -> Resolution.replace(replacement));

        assertThat(idOf(state)).isEqualTo(3);
    }

    /// A codec whose `read` does not give back what `write` wrote breaks D1 and D3 (K2), and nothing in a save can
    /// show it: the value it reads is the value decoded.
    @Test
    void aNonIdempotentCodecIsNotDetected() {
        var state = decode(new ReadingCodec(input -> new SaveFixtures.Item(input.readInt() + 1)), Migration.DEFAULT);

        assertThat(idOf(state)).isEqualTo(SAVED_ID + 1);
        assertThat(state.report()).isEqualTo(List.of());
    }

    /// A codec of [SaveFixtures.Item] whose reads the tests choose.
    private interface Reader {

        SaveFixtures.Item read(DataInput input) throws IOException;
    }

    private static final class ReadingCodec implements ValueCodec<SaveFixtures.Item> {

        private final Reader reader;

        ReadingCodec(Reader reader) {
            this.reader = reader;
        }

        @Override
        public void write(SaveFixtures.Item value, DataOutput output) throws IOException {
            output.writeInt(value.id());
        }

        @Override
        public SaveFixtures.Item read(DataInput input) throws IOException {
            return reader.read(input);
        }
    }

    /// A codec of [SaveFixtures.Item] as the compiler sees it, whose proxy returns what Java's types forbid.
    private interface ItemCodec extends ValueCodec<SaveFixtures.Item> {}
}
