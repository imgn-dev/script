package be.imgn.script.internal.save;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

/// Every prefix of every seed (milestone 7 design 16.5): each is rejected with [be.imgn.script
/// .InvalidSaveException] alone, within the allocation bound of [ParseOracle], whether its checksum is the
/// prefix's last four bytes or recomputed, so that the reader, not only the checksum, meets the cut at every
/// section boundary and inside every section.
class SaveTruncationTest {

    /// The magic and the format version.
    private static final int HEADER_BYTES = 12;

    private static final int CHECKSUM_BYTES = Integer.BYTES;

    @Test
    void theSeedsAreSmallAndWellFormed() {
        for (var seed : SaveSeeds.all()) {
            assertThat(seed.length).isLessThanOrEqualTo(SaveSeeds.MAXIMUM_SIZE);
            assertThat(ParseOracle.parse(seed)).isNull();
        }
    }

    @Test
    void everyPrefixIsRejected() {
        for (var seed : SaveSeeds.all()) {
            for (var length = 0; length < seed.length; length++) {
                ParseOracle.rejected(Arrays.copyOf(seed, length));
            }
        }
    }

    /// With the checksum recomputed over the prefix, only the reader can see the cut; the frame's sections end
    /// at every offset in turn.
    @Test
    void everyPrefixWithItsChecksumRecomputedIsRejected() {
        for (var seed : SaveSeeds.all()) {
            for (var length = HEADER_BYTES; length < seed.length - CHECKSUM_BYTES; length++) {
                var prefix = Arrays.copyOf(seed, length + CHECKSUM_BYTES);
                ParseOracle.rejected(SaveFileBuilder.withCrc(prefix));
            }
        }
    }
}
