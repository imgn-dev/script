package be.imgn.script;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

/// Writes and reads the Java objects of one class that VM state holds, so that [Vm#save()] can save them: a
/// codec is registered on an engine under a name with [Engine.Builder#declareCodec(String, Class, ValueCodec)],
/// and the name, not the class, goes into the save.
///
/// A codec writes only primitives, strings and bytes: no reference to another VM value or Java object of the
/// save. A host whose objects refer to each other writes identifiers (an entity's id) and resolves them in
/// [#read(DataInput)] against its own world. A codec versions its own bytes (a leading version number is the
/// usual way), so that changing its encoding keeps reading old saves.
///
/// A codec must be **deterministic**: the same object in the same host state writes the same bytes, so that the
/// same VM state always saves to the same bytes. It must also be **idempotent**: writing what
/// [#read(DataInput)] returned gives the bytes it read back. Codecs run on the VM's thread, inside [Vm#save()],
/// and may not call the VM: every method of the VM throws an [IllegalStateException] while it saves.
///
/// @param <T> the class of the objects it writes
/// @since 0.1.0
public interface ValueCodec<T> {

    /// Writes `value` to `output`, which is big-endian.
    ///
    /// @param value the object, never `null`: the VM writes `null` itself
    /// @param output where to write it
    /// @throws IOException if writing fails; the save then fails with an [IllegalStateException] naming the
    ///     codec and the value's path, this exception as its cause, as it does for any exception of the codec
    /// @since 0.1.0
    void write(T value, DataOutput output) throws IOException;

    /// Reads an object that [#write(Object, DataOutput)] wrote. `input` holds exactly the bytes it wrote;
    /// reading past them throws an [java.io.EOFException].
    ///
    /// @param input the bytes to read, all of which must be read
    /// @return the object, never `null`
    /// @throws IOException if reading fails
    /// @since 0.1.0
    T read(DataInput input) throws IOException;
}
