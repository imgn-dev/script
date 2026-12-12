package be.imgn.script.internal.save;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Random;
import org.junit.jupiter.api.Test;

/// Random changes to the seeds (milestone 7 design 16.5): [#COUNT] inputs from a fixed random seed, each a seed
/// with a few bytes changed, inserted, removed or copied from elsewhere, and its checksum recomputed so that
/// the reader meets every change. Each parses or is rejected with [be.imgn.script.InvalidSaveException] alone,
/// within the allocation bound of [ParseOracle]; a seeded sample of those that parse is restored under
/// [RestoreOracle], every other one under its migration that resolves functions. The properties
/// `save.fuzz.count` and `save.fuzz.restored` set the counts, for longer runs.
class SaveFuzzTest {

    private static final int COUNT = Integer.getInteger("save.fuzz.count", 20_000);

    /// The number of inputs that parse and are restored (plan refinement 11).
    private static final int RESTORED = Integer.getInteger("save.fuzz.restored", 300);

    /// The seed of the random numbers: a failure reproduces.
    private static final long RANDOM_SEED = 0x5ca1ab1eL;

    private static final int MAXIMUM_CHANGES = 8;
    private static final int CHANGE_KINDS = 5;
    private static final int CHECKSUM_BYTES = Integer.BYTES;

    /// Values more likely than others to break a count or an index: the edges of a varint's bytes and of a
    /// 32-bit value.
    private static final int[] INTERESTING = {0x00, 0x01, 0x7F, 0x80, 0xFF, 0xFE, 0x40, 0x3F};

    @Test
    void randomChangesParseOrAreRejectedAndASampleRestores() {
        var random = new Random(RANDOM_SEED);
        var seeds = SaveSeeds.seeds();
        var rejected = 0;
        var parsed = new ArrayList<Parsed>();
        for (var index = 0; index < COUNT; index++) {
            var seed = seeds.get(index % seeds.size());
            var input = SaveFileBuilder.withCrc(changed(seed.bytes(), random));
            if (ParseOracle.parse(input) == null) {
                parsed.add(new Parsed(seed, input));
            } else {
                rejected++;
            }
        }
        Collections.shuffle(parsed, random);
        var restored = parsed.subList(0, Math.min(RESTORED, parsed.size()));
        var restoredRejected = 0;
        for (var index = 0; index < restored.size(); index++) {
            var input = restored.get(index);
            var migration = RestoreOracle.sampleMigration(index);
            if (RestoreOracle.restored(RestoreOracle.targetOf(input.seed), input.bytes, migration)
                            .failure()
                    != null) {
                restoredRejected++;
            }
        }

        assertThat(rejected).isGreaterThan(COUNT / 2);
        assertThat(restoredRejected).isPositive().isLessThan(restored.size());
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

    /// An input that parsed, and the seed it was made from.
    private static final class Parsed {

        private final SaveSeeds.Seed seed;
        private final byte[] bytes;

        Parsed(SaveSeeds.Seed seed, byte[] bytes) {
            this.seed = seed;
            this.bytes = bytes;
        }
    }
}
