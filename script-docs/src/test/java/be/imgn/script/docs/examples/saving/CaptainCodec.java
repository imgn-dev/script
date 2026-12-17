package be.imgn.script.docs.examples.saving;

import be.imgn.script.ValueCodec;
import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

/// Saves a captain by name, and finds it in the roster again on a restore.
final class CaptainCodec implements ValueCodec<Captain> {

    private static final int VERSION = 1;

    @Override
    public void write(Captain captain, DataOutput output) throws IOException {
        output.writeByte(VERSION);
        output.writeUTF(captain.name());
    }

    @Override
    public Captain read(DataInput input) throws IOException {
        var version = input.readByte();
        if (version != VERSION) {
            throw new IOException("unknown captain version " + version);
        }
        return Captain.named(input.readUTF());
    }
}
