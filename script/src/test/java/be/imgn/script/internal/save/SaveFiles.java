package be.imgn.script.internal.save;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.CRC32C;

/// Reads the frame of a save in tests: checks its magic, version, section order and CRC32C, and returns each
/// section's content as hexadecimal text, so that a test compares a save's bytes section by section.
final class SaveFiles {

    private static final HexFormat HEX = HexFormat.ofDelimiter(" ");
    private static final int HEADER_LENGTH = 12;
    private static final int CRC_LENGTH = 4;
    private static final int SECTION_COUNT = 9;
    private static final int VARINT_BITS = 7;
    private static final int VARINT_PAYLOAD = 0x7F;
    private static final int VARINT_MORE = 0x80;
    private static final int BYTE_MASK = 0xFF;

    private SaveFiles() {}

    /// Returns `bytes` as hexadecimal text, two digits per byte separated by spaces.
    static String hex(byte[] bytes) {
        return HEX.formatHex(bytes);
    }

    /// Returns `text`, hexadecimal bytes laid out freely, in the form of [#hex(byte[])]: lower case, one space
    /// between bytes.
    static String normalised(String text) {
        return hex(bytes(text));
    }

    /// Returns the hexadecimal text `text` as bytes; spaces and line breaks are ignored.
    static byte[] bytes(String text) {
        return HexFormat.of().parseHex(text.replaceAll("\\s", ""));
    }

    /// Returns the contents of the nine sections of `save`, as hexadecimal text, after checking its frame: the
    /// magic, version 1, sections 1 to 9 in order, and the CRC32C of everything before the trailer.
    static List<String> sections(byte[] save) {
        assertThat(Arrays.copyOf(save, HEADER_LENGTH)).isEqualTo(bytes("89 53 43 52 0D 0A 1A 0A 01 00 00 00"));
        var crc = new CRC32C();
        crc.update(save, 0, save.length - CRC_LENGTH);
        var trailer = Arrays.copyOfRange(save, save.length - CRC_LENGTH, save.length);
        var expectedCrc = (int) crc.getValue();
        assertThat(trailer).isEqualTo(new byte[] {
            (byte) expectedCrc, (byte) (expectedCrc >>> 8), (byte) (expectedCrc >>> 16), (byte) (expectedCrc >>> 24)
        });
        var contents = new ArrayList<String>();
        var position = HEADER_LENGTH;
        for (var kind = 1; kind <= SECTION_COUNT; kind++) {
            assertThat(save[position] & BYTE_MASK).as("section kind").isEqualTo(kind);
            position++;
            var length = 0;
            var shift = 0;
            int next;
            do {
                next = save[position++] & BYTE_MASK;
                length |= (next & VARINT_PAYLOAD) << shift;
                shift += VARINT_BITS;
            } while ((next & VARINT_MORE) != 0);
            contents.add(hex(Arrays.copyOfRange(save, position, position + length)));
            position += length;
        }
        assertThat(position).as("end of the sections").isEqualTo(save.length - CRC_LENGTH);
        return contents;
    }
}
