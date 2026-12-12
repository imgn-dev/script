package be.imgn.script.internal.save;

import be.imgn.script.InvalidSaveException;
import be.imgn.script.internal.ApiAccess;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// Reads the primitive encodings of a save (milestone 7 design 4.2) from untrusted bytes, every read checked
/// against the end of the section being read: little-endian fixed-width numbers, unsigned LEB128 varints of at most
/// 5 bytes decoded into a `long` and checked against 32 bits (R2-m3), and strings, new ones and back-references
/// to the file's earlier strings. Counts are checked against the bytes left before anything is allocated for them
/// (V2). Equal strings are one object: a new string equal to an earlier one is replaced by it, so that every
/// check of names compares objects, at a cost independent of their length, and a name repeated through
/// back-references is never compared or hashed again character by character. A malformed input throws
/// [InvalidSaveException] with the offset of the problem and [DecodeContext]'s context; nothing else escapes.
/// Used on one thread.
final class SaveInput {

    private static final int BYTE_MASK = 0xFF;
    private static final int VARINT_PAYLOAD_BITS = 7;
    private static final int VARINT_PAYLOAD_MASK = 0x7F;
    private static final int VARINT_CONTINUATION = 0x80;
    private static final int VARINT_MAXIMUM_BYTES = 5;
    private static final long UNSIGNED_INT_MAXIMUM = 0xFFFF_FFFFL;

    private final byte[] bytes;
    private final DecodeContext context;

    /// The file's strings, numbered in the order they first occur, for back-references.
    private final List<String> strings = new ArrayList<>();

    /// The one object of each distinct string read, by content. Looked up only.
    private final Map<String, String> canonical = new HashMap<>();

    private int position;
    private int limit;

    /// Creates the input of `bytes`, read up to `limit`, every message given the context `context`.
    SaveInput(byte[] bytes, int limit, DecodeContext context) {
        this.bytes = bytes;
        this.limit = limit;
        this.context = context;
    }

    /// Returns the context of the messages.
    DecodeContext context() {
        return context;
    }

    /// Returns the offset of the next byte.
    int position() {
        return position;
    }

    /// Moves to `offset`, within the bytes.
    void moveTo(int offset) {
        position = offset;
    }

    /// Returns the offset where reading must stop: the end of the section being read.
    int limit() {
        return limit;
    }

    /// Makes `end` the offset where reading must stop.
    void limitTo(int end) {
        limit = end;
    }

    /// Returns the number of bytes left before the limit.
    int remaining() {
        return limit - position;
    }

    /// Returns the exception of a problem found at `offset`, with the context.
    InvalidSaveException failure(int offset, String problem) {
        return failureWithoutContext(
                offset, "invalid save at byte " + offset + " (" + context.describe() + "): " + problem);
    }

    /// Returns the exception whose message is `message` whole, found at `offset`.
    static InvalidSaveException failureWithoutContext(int offset, String message) {
        return ApiAccess.factory().newInvalidSaveException(offset, message);
    }

    /// Checks that `count` entries of `bytesEach` bytes each fit in the bytes left.
    void requireBytes(long count, long bytesEach, String entries, int offset) {
        var needed = count * bytesEach;
        if (needed > remaining()) {
            throw failure(offset, count + " " + entries + " need " + needed + " bytes, " + remaining() + " are left");
        }
    }

    /// Reads an unsigned byte.
    int readByte() {
        if (position >= limit) {
            throw failure(position, "the data ends here");
        }
        var value = bytes[position] & BYTE_MASK;
        position++;
        return value;
    }

    /// Reads a byte that must be 0 or 1, `what` naming it in a message.
    boolean readFlag(String what) {
        var offset = position;
        var value = readByte();
        if (value > 1) {
            throw failure(offset, what + " byte is " + value + ": it must be 0 or 1");
        }
        return value == 1;
    }

    /// Reads 4 bytes, little-endian.
    int readInt() {
        requireBytes(1, Integer.BYTES, "number", position);
        var value = 0;
        for (var index = 0; index < Integer.BYTES; index++) {
            value |= (bytes[position + index] & BYTE_MASK) << (Byte.SIZE * index);
        }
        position += Integer.BYTES;
        return value;
    }

    /// Reads 8 bytes, little-endian.
    long readLong() {
        requireBytes(1, Long.BYTES, "number", position);
        var value = 0L;
        for (var index = 0; index < Long.BYTES; index++) {
            value |= (bytes[position + index] & (long) BYTE_MASK) << (Byte.SIZE * index);
        }
        position += Long.BYTES;
        return value;
    }

    /// Reads an unsigned varint of at most 5 bytes and 32 bits; longer encodings than the shortest are accepted
    /// (design 4.10).
    long readVarint() {
        var start = position;
        var value = 0L;
        for (var index = 0; index < VARINT_MAXIMUM_BYTES; index++) {
            var next = readByte();
            value |= (long) (next & VARINT_PAYLOAD_MASK) << (VARINT_PAYLOAD_BITS * index);
            if ((next & VARINT_CONTINUATION) == 0) {
                if (value > UNSIGNED_INT_MAXIMUM) {
                    throw failure(start, "a varint above 32 bits");
                }
                return value;
            }
        }
        throw failure(start, "a varint longer than 5 bytes");
    }

    /// Reads an index into a table of `size` entries of `what`.
    int readIndex(int size, String what) {
        var start = position;
        var value = readVarint();
        if (value >= size) {
            throw failure(start, what + " " + value + " does not exist: there are " + size);
        }
        return (int) value;
    }

    /// Reads a count of `what`, each of which takes at least `minimumBytesEach` bytes, and checks that they fit in
    /// the bytes left (V2). The count is charged to [SaveWork]: it is the trip count of the loop that reads them.
    int readCount(int minimumBytesEach, String what) {
        var start = position;
        var count = readVarint();
        requireBytes(count, minimumBytesEach, what, start);
        SaveWork.charge(count + 1);
        return (int) count;
    }

    /// Reads the length of a collection of `what`, which may be at most `maximum`, each taking at least
    /// `minimumBytesEach` bytes (V2, R2-m3). The loops over the elements are charged where the elements are read,
    /// each through a leaf, a tag or a byte of a struct without fields ([SequenceReader]), or a host array's
    /// column ([HostArrayReader]).
    int readLength(int maximum, int minimumBytesEach, String what) {
        var start = position;
        var length = readVarint();
        if (length > maximum) {
            throw failure(start, "a length of " + length + " is above the maximum, " + maximum);
        }
        requireBytes(length, minimumBytesEach, what, start);
        return (int) length;
    }

    /// Reads a string that may not be `null`, `what` naming it in a message.
    String readString(String what) {
        var start = position;
        var string = readNullableString();
        if (string == null) {
            throw failure(start, what + " is null");
        }
        return string;
    }

    /// Reads a string or `null` (design 4.2): a new string of Latin-1 or UTF-16LE units, or a back-reference to an
    /// earlier string of the file. Equal strings are returned as one object.
    @Nullable
    String readNullableString() {
        var start = position;
        var header = readVarint();
        if (header == SaveFormat.STRING_NULL) {
            return null;
        }
        if ((header & SaveFormat.STRING_NEW) == 0) {
            var number = header / 2 - 1;
            if (number >= strings.size()) {
                throw failure(start, "string " + number + " does not exist: there are " + strings.size());
            }
            return strings.get((int) number);
        }
        var units = header >>> SaveFormat.STRING_LENGTH_SHIFT;
        var utf16 = (header & SaveFormat.STRING_UTF16) != 0;
        requireBytes(units, utf16 ? Character.BYTES : 1, "string units", start);
        var read = utf16 ? readUtf16((int) units) : readLatin1((int) units);
        // Reading and hashing a new string costs its units, which its bytes paid for.
        SaveWork.charge(units + 1);
        var earlier = canonical.putIfAbsent(read, read);
        var string = earlier == null ? read : earlier;
        strings.add(string);
        return string;
    }

    private String readLatin1(int units) {
        if (units == 0) {
            return "";
        }
        var string = new String(bytes, position, units, StandardCharsets.ISO_8859_1);
        position += units;
        return string;
    }

    private String readUtf16(int units) {
        var chars = new char[units];
        for (var index = 0; index < units; index++) {
            chars[index] = (char) ((bytes[position] & BYTE_MASK) | ((bytes[position + 1] & BYTE_MASK) << Byte.SIZE));
            position += Character.BYTES;
        }
        return new String(chars);
    }

    /// Reads `length` bytes, which the caller checked are left.
    byte[] readBytes(int length) {
        requireBytes(length, 1, "bytes", position);
        var block = new byte[length];
        System.arraycopy(bytes, position, block, 0, length);
        position += length;
        return block;
    }

    /// Checks that the section's content ends exactly at its end.
    void requireEnd() {
        if (position != limit) {
            throw failure(position, (limit - position) + " bytes are left after the content");
        }
    }
}
