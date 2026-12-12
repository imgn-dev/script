package be.imgn.script.internal.save;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;

/// Runs a codec on a Java object of a save (milestone 7 design 8.1): its bytes, which the `JAVA` section holds
/// as a length-prefixed block.
final class CodecBlocks {

    private CodecBlocks() {}

    /// Returns the bytes `codec` writes for `object`, found at `path`.
    ///
    /// @throws IllegalStateException if the codec throws, with its exception as the cause (W1)
    static byte[] write(CodecTable.Codec codec, Object object, String path) {
        var bytes = new ByteArrayOutputStream();
        var failure = codec.write(object, new DataOutputStream(bytes));
        if (failure != null) {
            throw new IllegalStateException(
                    "cannot save: codec '" + codec.name() + "' failed at '" + path + "'", failure);
        }
        return bytes.toByteArray();
    }
}
