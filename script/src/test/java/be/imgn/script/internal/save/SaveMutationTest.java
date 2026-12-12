package be.imgn.script.internal.save;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;

/// Every byte of every seed changed four ways (milestone 7 design 16.5): its low bit, its high bit, all its bits,
/// and set to zero. With the checksum as written, every change is rejected; with the checksum recomputed, the
/// reader meets the change, and each result either parses or is rejected with [be.imgn.script
/// .InvalidSaveException] alone, within the allocation bound of [ParseOracle].
class SaveMutationTest {

    private static final int LOW_BIT = 0x01;
    private static final int HIGH_BIT = 0x80;
    private static final int ALL_BITS = 0xFF;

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
    void everyChangedByteBehindAValidChecksumParsesOrIsRejected() {
        var rejected = 0;
        var cases = 0;
        for (var seed : SaveSeeds.all()) {
            for (var offset = 0; offset < seed.length; offset++) {
                for (var mutation : MUTATIONS) {
                    if (ParseOracle.parse(SaveFileBuilder.withCrc(mutated(seed, offset, mutation))) != null) {
                        rejected++;
                    }
                    cases++;
                }
            }
        }

        // Many changes break a rule (those of string units and float bits do not); a test whose cases all
        // parsed would check nothing.
        assertThat(rejected).isGreaterThan(cases / 3);
    }

    private static byte[] mutated(byte[] seed, int offset, IntUnaryOperator mutation) {
        var mutated = seed.clone();
        mutated[offset] = (byte) mutation.applyAsInt(Byte.toUnsignedInt(seed[offset]));
        return mutated;
    }
}
