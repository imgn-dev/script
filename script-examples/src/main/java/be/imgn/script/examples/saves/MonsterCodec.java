package be.imgn.script.examples.saves;

import be.imgn.script.ValueCodec;
import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.List;

/// Saves a [Monster] by its id, and finds it again in the host's bestiary when a save is restored. The first byte
/// is the version of the codec's own bytes, so that a later version of the game can change them and still read
/// old saves.
final class MonsterCodec implements ValueCodec<Monster> {

    private static final int VERSION = 1;

    private final List<Monster> bestiary;

    MonsterCodec(List<Monster> bestiary) {
        this.bestiary = bestiary;
    }

    @Override
    public void write(Monster value, DataOutput output) throws IOException {
        output.writeByte(VERSION);
        output.writeInt(value.id());
    }

    @Override
    public Monster read(DataInput input) throws IOException {
        var version = input.readByte();
        if (version != VERSION) {
            throw new IOException("unknown version " + version + " of a saved monster");
        }
        var id = input.readInt();
        if (id < 0 || id >= bestiary.size()) {
            throw new IOException("no monster has the id " + id);
        }
        return bestiary.get(id);
    }
}
