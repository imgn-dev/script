package be.imgn.script.internal.save;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Random;
import org.junit.jupiter.api.Test;

/// Random changes to the seeds (milestone 7 design 16.5): [#COUNT] inputs from a fixed random seed, each a seed
/// with a few bytes changed, inserted, removed or copied from elsewhere, and its checksum recomputed so that the
/// reader meets every change. Each parses or is rejected with [be.imgn.script.InvalidSaveException] alone, within
/// the allocation bound of [ParseOracle]. The property `save.fuzz.count` sets the count, for longer runs.
class SaveFuzzTest {

    private static final int COUNT = Integer.getInteger("save.fuzz.count", 20_000);

    /// The seed of the random numbers: a failure reproduces.
    private static final long RANDOM_SEED = 0x5ca1ab1eL;

    private static final int MAXIMUM_CHANGES = 8;
    private static final int CHANGE_KINDS = 5;
    private static final int CHECKSUM_BYTES = Integer.BYTES;

    /// Values more likely than others to break a count or an index: the edges of a varint's bytes and of a
    /// 32-bit value.
    private static final int[] INTERESTING = {0x00, 0x01, 0x7F, 0x80, 0xFF, 0xFE, 0x40, 0x3F};

    @Test
    void randomChangesParseOrAreRejected() {
        var random = new Random(RANDOM_SEED);
        var seeds = SaveSeeds.all();
        var rejected = 0;
        for (var index = 0; index < COUNT; index++) {
            var seed = seeds.get(index % seeds.size());
            var input = SaveFileBuilder.withCrc(changed(seed, random));
            if (ParseOracle.parse(input) != null) {
                rejected++;
            }
        }

        assertThat(rejected).isGreaterThan(COUNT / 2);
    }

    private static byte[] changed(byte[] seed, Random random) {
        var bytes = seed;
        var changes = 1 + random.nextInt(MAXIMUM_CHANGES);
        for (var change = 0; change < changes; change++) {
            bytes = change(bytes, random);
        }
        return bytes;
    }

    /// Returns `bytes` with one change at a random offset before the checksum.
    private static byte[] change(byte[] bytes, Random random) {
        var content = bytes.length - CHECKSUM_BYTES;
        if (content <= 0) {
            return bytes;
        }
        var offset = random.nextInt(content);
        return switch (random.nextInt(CHANGE_KINDS)) {
            case 0 -> replaced(bytes, offset, (byte) random.nextInt(1 << Byte.SIZE));
            case 1 -> replaced(bytes, offset, (byte) INTERESTING[random.nextInt(INTERESTING.length)]);
            case 2 -> inserted(bytes, offset, (byte) INTERESTING[random.nextInt(INTERESTING.length)]);
            case 3 -> removed(bytes, offset);
            default -> copied(bytes, offset, random.nextInt(content), 1 + random.nextInt(MAXIMUM_CHANGES));
        };
    }

    private static byte[] replaced(byte[] bytes, int offset, byte value) {
        var result = bytes.clone();
        result[offset] = value;
        return result;
    }

    private static byte[] inserted(byte[] bytes, int offset, byte value) {
        var result = new byte[bytes.length + 1];
        System.arraycopy(bytes, 0, result, 0, offset);
        result[offset] = value;
        System.arraycopy(bytes, offset, result, offset + 1, bytes.length - offset);
        return result;
    }

    private static byte[] removed(byte[] bytes, int offset) {
        var result = new byte[bytes.length - 1];
        System.arraycopy(bytes, 0, result, 0, offset);
        System.arraycopy(bytes, offset + 1, result, offset, bytes.length - offset - 1);
        return result;
    }

    /// Returns `bytes` with up to `length` bytes from `source` written over those from `offset`.
    private static byte[] copied(byte[] bytes, int offset, int source, int length) {
        var result = bytes.clone();
        var count = Math.min(length, Math.min(bytes.length - CHECKSUM_BYTES - offset, bytes.length - source));
        System.arraycopy(bytes, source, result, offset, count);
        return result;
    }
}
