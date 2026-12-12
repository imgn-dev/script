package be.imgn.script.benchmarks;

import be.imgn.script.ValueCodec;
import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

/// Saves a [Token] by its id, as a host saves a handle to one of its game objects.
final class TokenCodec implements ValueCodec<Token> {

    @Override
    public void write(Token value, DataOutput output) throws IOException {
        output.writeInt(value.id());
    }

    @Override
    public Token read(DataInput input) throws IOException {
        return new Token(input.readInt());
    }
}
