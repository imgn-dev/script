package be.imgn.script;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.save.SaveDecoder;
import be.imgn.script.internal.save.SaveDirectory;
import java.util.List;
import java.util.OptionalInt;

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
    private final SaveDirectory directory;

    private SavedVm(byte[] bytes, SaveDirectory directory) {
        this.bytes = bytes;
        this.directory = directory;
    }

    /// Parses and checks `bytes`, a save written by [Vm#save()] or [Vm#save(java.util.Set)].
    ///
    /// Every release of the library reads the saves of every format version an earlier release wrote; a save of a
    /// version it does not read throws [UnsupportedSaveVersionException], which says which versions it reads.
    ///
    /// @param bytes the bytes of the save, copied
    /// @return the parsed save
    /// @throws NullPointerException if `bytes` is `null`
    /// @throws UnsupportedSaveVersionException if the bytes are a save of a format version this library does not
    ///     read: a later one, written by a later release
    /// @throws InvalidSaveException if the bytes are not a save of imgn script, are damaged, or are malformed; its
    ///     offset is that of the byte where decoding found the problem
    /// @since 0.1.0
    public static SavedVm parse(byte[] bytes) {
        requireNonNull(bytes, "bytes");
        var copy = bytes.clone();
        return new SavedVm(copy, SaveDecoder.parse(copy));
    }

    /// Returns the version of the format the save was written in.
    ///
    /// @return the format version: 3 for the saves this library writes, or 1 or 2 for an older save it still reads
    /// @since 0.1.0
    public int formatVersion() {
        return directory.formatVersion();
    }

    /// Returns the names of the modules whose state the save holds, in the order of their positions in the VM
    /// that wrote it: whole dotted names (`monsters.skeleton`); for a save of chosen modules
    /// ([Vm#save(java.util.Set)]), those modules only. A save from an untrusted source may hold any distinct
    /// strings; a restore only matches them to the current modules by name.
    ///
    /// @return the module names, unmodifiable
    /// @since 0.1.0
    public List<String> moduleNames() {
        return directory.moduleNames();
    }

    /// Returns whether the save holds the state of the built-in random generator: it does when the engine of the
    /// VM that wrote it has the built-in generator ([Engine.Builder#builtInRandom(boolean)]), and it then
    /// restores only into a VM of such an engine; a save without it restores only into a VM of an engine without
    /// the built-in generator.
    ///
    /// @return `true` if the save holds the generator's state
    /// @since 0.1.0
    public boolean holdsGenerator() {
        return directory.holdsGenerator();
    }

    /// Returns the ticks per second of the clock the save holds, if it counts ticks
    /// ([Engine.Builder#ticksPerSecond(int)]), or nothing for a clock in seconds, as every save of format 1 or 2
    /// holds: the save restores only into a VM of an engine with the same clock.
    ///
    /// @return the ticks per second of the saved clock, or an empty value for a clock in seconds
    /// @since 0.1.0
    public OptionalInt ticksPerSecond() {
        var rate = directory.ticksPerSecond();
        return rate == 0 ? OptionalInt.empty() : OptionalInt.of(rate);
    }

    /// Returns the bytes of the save, which no one may change: for restoring it.
    byte[] bytes() {
        return bytes;
    }

    /// Returns what parsing the save kept besides its bytes.
    SaveDirectory directory() {
        return directory;
    }
}
