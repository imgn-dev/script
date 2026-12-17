package be.imgn.script;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.save.SaveDecoder;
import java.util.List;

/// A save of a VM's state, parsed and checked: the bytes [Vm#save()] returned, ready to be restored.
///
/// [#parse(byte\[\])] checks the whole file against every rule that needs the file alone (milestone 7 design 6):
/// its frame and checksum, its schema, the bounds of every count and index, the types of every reference, the
/// registry lists, and that no key of a map repeats. Bytes from an untrusted source, a file edited by hand or a
/// hostile mod included, either parse or throw [InvalidSaveException], with memory and time bounded by their size;
/// parsing loads no class named by the file and runs no code. What depends on the restoring engine and on the
/// current code is checked when the save is restored.
///
/// Parsing checks what safety needs, not that the file is exactly what [Vm#save()] writes: it accepts a file
/// whose order or encodings differ from the writer's, such as a longer varint or a string written twice. That
/// the same state saves to the same bytes is a property of the writer alone.
///
/// A `SavedVm` is immutable and thread-safe: it keeps its own copy of the bytes. [#parse(byte\[\])] may run on any
/// thread, concurrently with the VM that wrote the save.
///
/// @since 0.1.0
public final class SavedVm {

    private final byte[] bytes;
    private final int formatVersion;
    private final List<String> moduleNames;

    private SavedVm(byte[] bytes, int formatVersion, List<String> moduleNames) {
        this.bytes = bytes;
        this.formatVersion = formatVersion;
        this.moduleNames = moduleNames;
    }

    /// Parses and checks `bytes`, a save written by [Vm#save()].
    ///
    /// @param bytes the bytes of the save, copied
    /// @return the parsed save
    /// @throws NullPointerException if `bytes` is `null`
    /// @throws InvalidSaveException if the bytes are not a save of imgn script, were written in a later format,
    ///     are damaged, or are malformed; its offset is that of the byte where decoding found the problem
    /// @since 0.1.0
    public static SavedVm parse(byte[] bytes) {
        requireNonNull(bytes, "bytes");
        var copy = bytes.clone();
        var directory = SaveDecoder.parse(copy);
        return new SavedVm(copy, directory.formatVersion(), directory.moduleNames());
    }

    /// Returns the version of the format the save was written in.
    ///
    /// @return the format version: 2 for the saves this engine writes, or 1 for an older save it still reads
    /// @since 0.1.0
    public int formatVersion() {
        return formatVersion;
    }

    /// Returns the names of the modules whose state the save holds, in the order of their positions in the VM
    /// that wrote it: whole dotted names (`monsters.skeleton`). A save from an untrusted source may hold any
    /// distinct strings; a restore only matches them to the current modules by name.
    ///
    /// @return the module names, unmodifiable
    /// @since 0.1.0
    public List<String> moduleNames() {
        return moduleNames;
    }

    /// Returns the bytes of the save, which no one may change: for restoring it.
    byte[] bytes() {
        return bytes;
    }
}
