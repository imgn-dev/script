package be.imgn.script.internal.save;

import java.util.Arrays;
import java.util.zip.CRC32C;

/// Builds a save from the content of its sections, with any version, and with the CRC32C of what comes before
/// the trailer, for hand-written hostile saves: each section defaults to the content of a VM without modules in
/// format 1, the version it defaults to, which the reader still reads; a builder of a save keeps its version.
final class SaveFileBuilder {

    /// The number of sections of formats 1 and 2.
    static final int SECTION_COUNT = 9;

    private static final int VERSION_OFFSET = 8;
    private static final int HEADER_LENGTH = 12;
    private static final int TRAILER_LENGTH = 4;
    private static final int BYTE_MASK = 0xFF;
    private static final int VARINT_PAYLOAD = 0x7F;
    private static final int VARINT_MORE = 0x80;
    private static final int VARINT_BITS = 7;

    private final byte[][] sections = new byte[SECTION_COUNT + 1][];
    private long version = SaveFormat.VERSION_1;

    SaveFileBuilder() {
        for (var kind = 1; kind <= SECTION_COUNT; kind++) {
            sections[kind] = new byte[] {0};
        }
        sections[SaveFormat.SECTION_SCHEMA] = new byte[5];
        sections[SaveFormat.SECTION_GENERATOR] = new byte[Long.BYTES];
    }

    /// Returns a builder holding the sections of `save`, a well-framed save.
    static SaveFileBuilder of(byte[] save) {
        var builder = new SaveFileBuilder();
        builder.version = 0;
        for (var index = Integer.BYTES - 1; index >= 0; index--) {
            builder.version = builder.version << Byte.SIZE | (save[VERSION_OFFSET + index] & BYTE_MASK);
        }
        var position = HEADER_LENGTH;
        for (var kind = 1; kind <= SECTION_COUNT; kind++) {
            position++;
            var length = 0;
            var shift = 0;
            int next;
            do {
                next = save[position++] & BYTE_MASK;
                length |= (next & VARINT_PAYLOAD) << shift;
                shift += VARINT_BITS;
            } while ((next & VARINT_MORE) != 0);
            builder.sections[kind] = Arrays.copyOfRange(save, position, position + length);
            position += length;
        }
        return builder;
    }

    /// Sets the content of the section of kind `kind`.
    SaveFileBuilder section(int kind, SaveBytes content) {
        return section(kind, content.toByteArray());
    }

    /// Sets the content of the section of kind `kind`.
    SaveFileBuilder section(int kind, byte[] content) {
        sections[kind] = content.clone();
        return this;
    }

    /// Returns the content of the section of kind `kind`.
    byte[] section(int kind) {
        return sections[kind].clone();
    }

    /// Sets the version written in the header.
    SaveFileBuilder version(long value) {
        version = value;
        return this;
    }

    /// Returns the save: the magic, the version, the sections in order, and the CRC32C.
    byte[] build() {
        var file = new SaveBytes().raw(SaveFormat.magic()).i32((int) version);
        for (var kind = 1; kind <= SECTION_COUNT; kind++) {
            file.u8(kind).varint(sections[kind].length).raw(sections[kind]);
        }
        return withCrc(file.i32(0).toByteArray());
    }

    /// Returns `save` with its trailer set to the CRC32C of every byte before it.
    static byte[] withCrc(byte[] save) {
        var fixed = save.clone();
        var crc = new CRC32C();
        crc.update(fixed, 0, fixed.length - TRAILER_LENGTH);
        var value = (int) crc.getValue();
        for (var index = 0; index < TRAILER_LENGTH; index++) {
            fixed[fixed.length - TRAILER_LENGTH + index] = (byte) (value >>> (Byte.SIZE * index));
        }
        return fixed;
    }
}
