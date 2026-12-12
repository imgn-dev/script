package be.imgn.script.internal.save;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.Checksum;
import org.jspecify.annotations.Nullable;

/// A growing buffer of the save format's primitive encodings (milestone 7 design 4.2): little-endian
/// fixed-width numbers, unsigned LEB128 varints of at most 32 bits in their shortest form, canonical `f32`s,
/// and strings, each distinct one written once per file and referred back to after (FMT1).
///
/// The buffers of one file share one table of strings, numbered in the order they are written: the writer
/// writes the sections in file order, each into its own buffer that the file's buffer then copies, so the
/// numbering follows the file. Used on one thread.
public final class SaveOutput {

    private static final int INITIAL_CAPACITY = 256;
    private static final int BYTE_MASK = 0xFF;
    private static final int VARINT_PAYLOAD_BITS = 7;
    private static final int VARINT_PAYLOAD_MASK = 0x7F;
    private static final int VARINT_CONTINUATION = 0x80;
    private static final long UNSIGNED_INT_MASK = 0xFFFF_FFFFL;
    private static final int LATIN1_MAXIMUM = 0xFF;

    private final Strings strings;
    private byte[] bytes = new byte[INITIAL_CAPACITY];
    private int size;

    /// Creates the buffer of a file, with a new table of strings.
    public SaveOutput() {
        this(new Strings());
    }

    private SaveOutput(Strings strings) {
        this.strings = strings;
    }

    /// Returns a new empty buffer that shares this one's table of strings: the buffer of a section, which this
    /// file's buffer copies once it is written.
    public SaveOutput section() {
        return new SaveOutput(strings);
    }

    /// Returns the number of bytes written.
    public int size() {
        return size;
    }

    /// Returns a copy of the bytes written.
    public byte[] toByteArray() {
        return Arrays.copyOf(bytes, size);
    }

    /// Writes the low 8 bits of `value`.
    public void writeByte(int value) {
        ensureCapacity(1);
        bytes[size] = (byte) value;
        size++;
    }

    /// Writes `value` as a byte, 1 or 0.
    public void writeBoolean(boolean value) {
        writeByte(value ? 1 : 0);
    }

    /// Writes `value` as 4 bytes, little-endian.
    public void writeInt(int value) {
        ensureCapacity(Integer.BYTES);
        for (var index = 0; index < Integer.BYTES; index++) {
            bytes[size + index] = (byte) (value >>> (Byte.SIZE * index));
        }
        size += Integer.BYTES;
    }

    /// Writes `value` as 8 bytes, little-endian.
    public void writeLong(long value) {
        ensureCapacity(Long.BYTES);
        for (var index = 0; index < Long.BYTES; index++) {
            bytes[size + index] = (byte) (value >>> (Byte.SIZE * index));
        }
        size += Long.BYTES;
    }

    /// Writes `value` as the 4 bytes of [Float#floatToIntBits(float)], which gives every NaN one bit pattern
    /// and keeps `-0.0` (design 4.2).
    public void writeFloat(float value) {
        writeInt(Float.floatToIntBits(value));
    }

    /// Writes `value`, read as an unsigned 32-bit number, as a varint in its shortest form.
    public void writeVarint(int value) {
        var remaining = value & UNSIGNED_INT_MASK;
        while (remaining > VARINT_PAYLOAD_MASK) {
            writeByte((int) (remaining & VARINT_PAYLOAD_MASK) | VARINT_CONTINUATION);
            remaining >>>= VARINT_PAYLOAD_BITS;
        }
        writeByte((int) remaining);
    }

    /// Writes `count`, a count, a length or an index, as a varint.
    ///
    /// @throws IllegalArgumentException if `count` is negative
    public void writeCount(int count) {
        if (count < 0) {
            throw new IllegalArgumentException("a count cannot be negative: " + count);
        }
        writeVarint(count);
    }

    /// Writes `string` (design 4.2): `null` as a header of 0; a string met before in the file as a
    /// back-reference to its number; a new one with its length and its units, Latin-1 bytes if every unit is at
    /// most `0xFF`, UTF-16LE otherwise, unpaired surrogates included.
    ///
    /// @throws IllegalStateException if the string has more units than a header can count
    public void writeString(@Nullable String string) {
        if (string == null) {
            writeVarint(SaveFormat.STRING_NULL);
            return;
        }
        var number = strings.numbers.get(string);
        if (number != null) {
            writeVarint((number + 1) * 2);
            return;
        }
        if (string.length() > SaveFormat.MAXIMUM_STRING_UNITS) {
            throw new IllegalStateException(
                    "cannot save: a string of " + string.length() + " units is longer than a save can hold");
        }
        strings.numbers.put(string, strings.numbers.size());
        // A new string is scanned, then copied: its units.
        SaveWork.charge(string.length());
        var latin1 = isLatin1(string);
        var header = (string.length() << SaveFormat.STRING_LENGTH_SHIFT)
                | (latin1 ? 0 : SaveFormat.STRING_UTF16)
                | SaveFormat.STRING_NEW;
        writeVarint(header);
        if (latin1) {
            writeLatin1(string);
        } else {
            writeUtf16(string);
        }
    }

    private static boolean isLatin1(String string) {
        for (var index = 0; index < string.length(); index++) {
            if (string.charAt(index) > LATIN1_MAXIMUM) {
                return false;
            }
        }
        return true;
    }

    private void writeLatin1(String string) {
        ensureCapacity(string.length());
        for (var index = 0; index < string.length(); index++) {
            bytes[size + index] = (byte) string.charAt(index);
        }
        size += string.length();
    }

    private void writeUtf16(String string) {
        ensureCapacity(string.length() * Character.BYTES);
        for (var index = 0; index < string.length(); index++) {
            var unit = string.charAt(index);
            bytes[size] = (byte) (unit & BYTE_MASK);
            bytes[size + 1] = (byte) (unit >>> Byte.SIZE);
            size += Character.BYTES;
        }
    }

    /// Writes `length` bytes of `source` from `offset`.
    public void writeBytes(byte[] source, int offset, int length) {
        ensureCapacity(length);
        System.arraycopy(source, offset, bytes, size, length);
        size += length;
    }

    /// Writes `section`, whose buffer is a buffer of this file: its kind, then the number of its bytes as a
    /// varint, then its bytes.
    public void writeSection(Section section) {
        writeByte(section.kind());
        writeCount(section.output().size);
        writeBytes(section.output().bytes, 0, section.output().size);
    }

    /// Returns the number of bytes [#writeSection(Section)] writes for `sections`.
    public static int sizeOfSections(List<Section> sections) {
        var total = 0L;
        for (var section : sections) {
            total += 1 + varintSize(section.output().size) + section.output().size;
        }
        if (total > Integer.MAX_VALUE - Byte.SIZE) {
            throw new IllegalStateException("cannot save: the save would be larger than an array can hold");
        }
        return (int) total;
    }

    private static int varintSize(int value) {
        var size = 1;
        for (var remaining = value & UNSIGNED_INT_MASK;
                remaining > VARINT_PAYLOAD_MASK;
                remaining >>>= VARINT_PAYLOAD_BITS) {
            size++;
        }
        return size;
    }

    /// Makes room for `extra` more bytes at once, so that writing them copies nothing.
    public void reserve(int extra) {
        ensureCapacity(extra);
    }

    /// Updates `checksum` with the bytes written.
    public void updateChecksum(Checksum checksum) {
        checksum.update(bytes, 0, size);
    }

    private void ensureCapacity(int extra) {
        var needed = (long) size + extra;
        if (needed > bytes.length) {
            if (needed > Integer.MAX_VALUE - Byte.SIZE) {
                throw new IllegalStateException("cannot save: the save would be larger than an array can hold");
            }
            var grown = Math.max(needed, Math.min((long) bytes.length * 2, Integer.MAX_VALUE - Byte.SIZE));
            bytes = Arrays.copyOf(bytes, (int) grown);
        }
    }

    /// A section of a file: its kind and the buffer holding its bytes.
    ///
    /// @param kind its kind
    /// @param output its buffer, a buffer of the file
    public record Section(int kind, SaveOutput output) {}

    /// The strings of one file, each numbered when first written. Looked up only, never iterated.
    private static final class Strings {
        private final Map<String, Integer> numbers = new HashMap<>();
    }
}
