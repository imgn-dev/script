package be.imgn.script.internal.save;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;

/// Every byte of every seed changed four ways (milestone 7 design 16.5): its low bit, its high bit, all its
/// bits, and set to zero. With the checksum as written, every change is rejected; with the checksum recomputed,
/// the reader meets the change, and each result either parses or is rejected with [be.imgn.script
/// .InvalidSaveException] alone, within the allocation bound of [ParseOracle]; a seeded sample of those that
/// parse is restored under [RestoreOracle], every other one under its migration that resolves functions.
class SaveMutationTest {

    private static final int LOW_BIT = 0x01;
    private static final int HIGH_BIT = 0x80;
    private static final int ALL_BITS = 0xFF;

    /// The number of changes per seed that parse and are restored (plan refinement 11).
    private static final int RESTORED_PER_SEED = 64;

    /// The seed of the sample's random numbers: a failure reproduces.
    private static final long RANDOM_SEED = 0x5eedL;

    private static final IntUnaryOperator[] MUTATIONS = {
        value -> value ^ LOW_BIT, value -> value ^ HIGH_BIT, value -> value ^ ALL_BITS, _ -> 0,
    };

    @Test
    void everyChangedByteFailsTheChecksum() {
        for (var seed : SaveSeeds.all()) {
            for (var offset = 0; offset < seed.length; offset++) {
                for (var mutation : MUTATIONS) {
                    var mutated = mutated(seed, offset, mutation);
                    if (mutated[offset] != seed[offset]) {
                        ParseOracle.rejected(mutated);
                    }
                }
            }
        }
    }

    @Test
    void everyChangedByteBehindAValidChecksumParsesOrIsRejectedAndASampleRestores() {
        var rejected = 0;
        var cases = 0;
        var random = new Random(RANDOM_SEED);
        var restored = 0;
        var restoredRejected = 0;
        for (var seed : SaveSeeds.seeds()) {
            var parsed = new ArrayList<byte[]>();
            for (var offset = 0; offset < seed.bytes().length; offset++) {
                for (var mutation : MUTATIONS) {
                    var input = SaveFileBuilder.withCrc(mutated(seed.bytes(), offset, mutation));
                    if (ParseOracle.parse(input) == null) {
                        parsed.add(input);
                    } else {
                        rejected++;
                    }
                    cases++;
                }
            }
            for (var input : sample(parsed, random)) {
                var migration = RestoreOracle.sampleMigration(restored);
                if (RestoreOracle.restored(RestoreOracle.targetOf(seed), input, migration)
                                .failure()
                        != null) {
                    restoredRejected++;
                }
                restored++;
            }
        }

        // Many changes break a rule (those of string units and float bits do not); a test whose cases all
        // parsed would check nothing.
        assertThat(rejected).isGreaterThan(cases / 3);
        // Both outcomes of a restore are met: changed names are mismatches, changed scalars restore.
        assertThat(restoredRejected).isPositive().isLessThan(restored);
    }

    /// Returns a seeded sample of [#RESTORED_PER_SEED] of `parsed`, or all of them if fewer.
    private static List<byte[]> sample(List<byte[]> parsed, Random random) {
        Collections.shuffle(parsed, random);
        return parsed.subList(0, Math.min(RESTORED_PER_SEED, parsed.size()));
    }

    private static byte[] mutated(byte[] seed, int offset, IntUnaryOperator mutation) {
        var mutated = seed.clone();
        mutated[offset] = (byte) mutation.applyAsInt(Byte.toUnsignedInt(seed[offset]));
        return mutated;
    }
}
