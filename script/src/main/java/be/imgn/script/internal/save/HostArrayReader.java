package be.imgn.script.internal.save;

import be.imgn.script.internal.runtime.support.ColumnStorage;
import java.util.ArrayList;

/// Reads the `HOST_ARRAYS` section of a save (milestone 7 design 4.9): each host array the engine opted in, by
/// distinct names, its length at most the maximum, and its columns by distinct names, each of kind `i32`, `i64`,
/// `f32` or `bool` with as many entries as the length.
final class HostArrayReader {

    /// The fewest bytes of a host array: its name, its length and its column count.
    private static final int ARRAY_BYTES = 3;

    /// The fewest bytes of a column: its name and its kind.
    private static final int COLUMN_BYTES = 2;

    private final SaveInput input;

    /// The format version of the save: a column of kind `i64` came with version 3.
    private final int version;

    HostArrayReader(SaveInput input, int version) {
        this.input = input;
        this.version = version;
    }

    /// Reads the section's content into `sink`.
    void read(SaveSink sink) {
        var count = input.readCount(ARRAY_BYTES, "host arrays");
        var names = new ArrayList<String>(count);
        var offsets = new int[count];
        for (var index = 0; index < count; index++) {
            offsets[index] = input.position();
            input.context().setPart("host array", null, index);
            var name = input.readString("a host array name");
            input.context().setPart("host array", name, index);
            names.add(name);
            var length = input.readLength(ColumnStorage.maximumLength(), 0, "elements");
            sink.beginHostArray(name, length);
            readColumns(length, sink);
        }
        var repeated = IndexSort.firstRepeatedName(names);
        if (repeated >= 0) {
            input.context().setPart("host array", null, repeated);
            throw input.failure(
                    offsets[repeated], "the host array " + BoundedText.quoted(names.get(repeated)) + " appears twice");
        }
        input.context().clearPart();
    }

    private void readColumns(int length, SaveSink sink) {
        var start = input.position();
        var count = input.readCount(COLUMN_BYTES, "columns");
        var names = new ArrayList<String>(count);
        for (var index = 0; index < count; index++) {
            var name = input.readString("a column name");
            input.context().setField(name, index);
            names.add(name);
            var kindOffset = input.position();
            var kind = input.readByte();
            if (kind == SaveFormat.TYPE_I64 && version < SaveFormat.VERSION) {
                throw input.failure(kindOffset, "a host array column of kind " + kind + " in format " + version);
            }
            switch (kind) {
                case SaveFormat.TYPE_I32 -> sink.hostColumn(name, readInts(length));
                case SaveFormat.TYPE_I64 -> sink.hostColumn(name, readLongs(length));
                case SaveFormat.TYPE_F32 -> sink.hostColumn(name, readFloats(length));
                case SaveFormat.TYPE_BOOL -> sink.hostColumn(name, readBools(length));
                default -> throw input.failure(kindOffset, "a host array column of kind " + kind);
            }
        }
        var repeated = IndexSort.firstRepeatedName(names);
        if (repeated >= 0) {
            throw input.failure(start, "the column " + BoundedText.quoted(names.get(repeated)) + " appears twice");
        }
    }

    private int[] readInts(int length) {
        input.requireBytes(length, Integer.BYTES, "i32 entries", input.position());
        SaveWork.charge(length);
        var values = new int[length];
        for (var index = 0; index < length; index++) {
            values[index] = input.readInt();
        }
        return values;
    }

    private long[] readLongs(int length) {
        input.requireBytes(length, Long.BYTES, "i64 entries", input.position());
        SaveWork.charge(length);
        var values = new long[length];
        for (var index = 0; index < length; index++) {
            values[index] = input.readLong();
        }
        return values;
    }

    private float[] readFloats(int length) {
        input.requireBytes(length, Float.BYTES, "f32 entries", input.position());
        SaveWork.charge(length);
        var values = new float[length];
        for (var index = 0; index < length; index++) {
            values[index] = Float.intBitsToFloat(input.readInt());
        }
        return values;
    }

    private boolean[] readBools(int length) {
        input.requireBytes(length, 1, "bool entries", input.position());
        SaveWork.charge(length);
        var values = new boolean[length];
        for (var index = 0; index < length; index++) {
            values[index] = input.readFlag("a bool");
        }
        return values;
    }
}
