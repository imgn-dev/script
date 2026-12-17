package be.imgn.script;

import java.io.Serial;

/// Thrown when a save was written in a format version this library does not read: a later version, written by a
/// newer library, or one older than the oldest it reads ([SavedVm#parse(byte\[\])]). The save may be sound; this
/// library cannot tell. Every version from [#oldestReadable()] to [#newestReadable()] is read, and each release of
/// the library reads every version an earlier release wrote, so a save of format 1 or later is refused only by a
/// library older than the one that wrote it.
///
/// It is an [InvalidSaveException] whose offset is that of the version, so a host that handles every unreadable
/// save alike catches that, and one that tells the player to update the game catches this.
///
/// @since 0.1.0
public final class UnsupportedSaveVersionException extends InvalidSaveException {

    @Serial
    private static final long serialVersionUID = 1L;

    private final long version;
    private final int oldestReadable;
    private final int newestReadable;

    UnsupportedSaveVersionException(int offset, long version, int oldestReadable, int newestReadable) {
        super(
                offset,
                "this save was written in format " + version + "; this library reads formats " + oldestReadable + " to "
                        + newestReadable);
        this.version = version;
        this.oldestReadable = oldestReadable;
        this.newestReadable = newestReadable;
    }

    /// Returns the format version the save names.
    ///
    /// @return the version, an unsigned 32-bit number as the save writes it
    /// @since 0.1.0
    public long version() {
        return version;
    }

    /// Returns the oldest format version this library reads.
    ///
    /// @return the oldest version read, 1
    /// @since 0.1.0
    public int oldestReadable() {
        return oldestReadable;
    }

    /// Returns the newest format version this library reads, the one it writes.
    ///
    /// @return the newest version read
    /// @since 0.1.0
    public int newestReadable() {
        return newestReadable;
    }

    /// Returns whether the save is newer than this library: written in a later format, by a later version of the
    /// library.
    ///
    /// @return `true` if the save's version is above [#newestReadable()]
    /// @since 0.1.0
    public boolean isNewer() {
        return version > newestReadable;
    }
}
