package be.imgn.script.testsuite;

import be.imgn.script.ValueCodec;
import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

/// The codec of the fixture classes that scripts hold in VM state (milestone 7 design 16.6, S14): it writes an
/// object as its id in the run's [FixtureObjects], and reads the id back as the same object.
final class FixtureCodec implements ValueCodec<Object> {

    @Override
    public void write(Object value, DataOutput output) throws IOException {
        output.writeInt(FixtureObjects.current().idOf(value));
    }

    @Override
    public Object read(DataInput input) throws IOException {
        return FixtureObjects.current().objectOf(input.readInt());
    }
}
