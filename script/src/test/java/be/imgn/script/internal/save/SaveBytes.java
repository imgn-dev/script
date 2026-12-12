package be.imgn.script.internal.save;

import java.io.ByteArrayOutputStream;
import java.util.HexFormat;

/// Writes the primitive encodings of the save format freely, for hand-written saves in tests: anything may be
/// written, canonical or not. Strings are always new strings of the file; [#backReference(int)] refers to the
/// file's string of a number the test counts itself.
final class SaveBytes {

    private static final int VARINT_PAYLOAD_BITS = 7;
    private static final int VARINT_PAYLOAD_MASK = 0x7F;
    private static final int VARINT_CONTINUATION = 0x80;
    private static final int LATIN1_MAXIMUM = 0xFF;

    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();

    /// Writes each of `values` as a byte.
    SaveBytes u8(int... values) {
        for (var value : values) {
            bytes.write(value);
        }
        return this;
    }

    /// Writes `value` as a varint in its shortest form, any 64-bit value, so that a test writes out-of-range ones.
    SaveBytes varint(long value) {
        var remaining = value;
        while ((remaining & ~(long) VARINT_PAYLOAD_MASK) != 0) {
            bytes.write((int) (remaining & VARINT_PAYLOAD_MASK) | VARINT_CONTINUATION);
            remaining >>>= VARINT_PAYLOAD_BITS;
        }
        bytes.write((int) remaining);
        return this;
    }

    /// Writes `value` as a varint of exactly `length` bytes, padded with continuation bytes.
    SaveBytes paddedVarint(long value, int length) {
        var remaining = value;
        for (var index = 0; index < length - 1; index++) {
            bytes.write((int) (remaining & VARINT_PAYLOAD_MASK) | VARINT_CONTINUATION);
            remaining >>>= VARINT_PAYLOAD_BITS;
        }
        bytes.write((int) remaining);
        return this;
    }

    /// Writes `value` as 4 bytes, little-endian.
    SaveBytes i32(int value) {
        for (var index = 0; index < Integer.BYTES; index++) {
            bytes.write(value >>> (Byte.SIZE * index));
        }
        return this;
    }

    /// Writes `value` as 8 bytes, little-endian.
    SaveBytes i64(long value) {
        for (var index = 0; index < Long.BYTES; index++) {
            bytes.write((int) (value >>> (Byte.SIZE * index)));
        }
        return this;
    }

    /// Writes `text` as a new string: Latin-1 if every unit fits a byte, UTF-16LE otherwise.
    SaveBytes string(String text) {
        var latin1 = text.chars().allMatch(unit -> unit <= LATIN1_MAXIMUM);
        if (!latin1) {
            return utf16(text);
        }
        varint(((long) text.length() << SaveFormat.STRING_LENGTH_SHIFT) | SaveFormat.STRING_NEW);
        for (var index = 0; index < text.length(); index++) {
            bytes.write(text.charAt(index));
        }
        return this;
    }

    /// Writes `text` as a new string of UTF-16LE units, even if Latin-1 would do.
    SaveBytes utf16(String text) {
        varint(((long) text.length() << SaveFormat.STRING_LENGTH_SHIFT)
                | SaveFormat.STRING_UTF16
                | SaveFormat.STRING_NEW);
        for (var index = 0; index < text.length(); index++) {
            bytes.write(text.charAt(index));
            bytes.write(text.charAt(index) >>> Byte.SIZE);
        }
        return this;
    }

    /// Writes a back-reference to the file's string number `number`.
    SaveBytes backReference(int number) {
        return varint((number + 1L) * 2);
    }

    /// Writes the bytes of the hexadecimal text `hex`; spaces are ignored.
    SaveBytes hex(String hex) {
        return raw(HexFormat.of().parseHex(hex.replaceAll("\\s", "")));
    }

    /// Writes `raw`.
    SaveBytes raw(byte[] raw) {
        bytes.writeBytes(raw);
        return this;
    }

    /// Writes the bytes of `other`.
    SaveBytes append(SaveBytes other) {
        return raw(other.toByteArray());
    }

    /// Returns the number of bytes written.
    int size() {
        return bytes.size();
    }

    /// Returns a copy of the bytes written.
    byte[] toByteArray() {
        return bytes.toByteArray();
    }
}
