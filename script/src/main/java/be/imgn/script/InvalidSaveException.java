package be.imgn.script;

import java.io.Serial;

/// Thrown when bytes given as a save are not a well-formed save: not a save at all, written in a format version
/// this library does not read ([UnsupportedSaveVersionException], a subclass), damaged (the checksum does not
/// match), or malformed, whether by accident or on purpose ([SavedVm#parse(byte\[\])]). Restoring a save throws it
/// too, for content the restoring engine refuses.
///
/// The message names the byte where decoding found the problem and what it was reading, as in `invalid save at
/// byte 1234 (OBJECTS, object 17, List<combat.Damage>, field 'amount'): 900000 entries need 3600000 bytes, 120 are
/// left`. A well-formed save that does not match the current code is not invalid: restoring it reports mismatches
/// instead.
///
/// @since 0.1.0
public sealed class InvalidSaveException extends IllegalArgumentException permits UnsupportedSaveVersionException {

    @Serial
    private static final long serialVersionUID = 1L;

    private final int offset;

    InvalidSaveException(int offset, String message) {
        super(message);
        this.offset = offset;
    }

    /// Returns the offset of the byte where decoding found the problem.
    ///
    /// @return the offset, from 0, the first byte of the save
    /// @since 0.1.0
    public int offset() {
        return offset;
    }
}
