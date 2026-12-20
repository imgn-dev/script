package be.imgn.script;

import static java.util.Objects.requireNonNull;

/// A position in a script source: the source name, the 1-based line and column where a range starts, and the
/// character offsets of the range; or, for a problem of a whole source, the source name alone ([#of(String)]).
///
/// Columns and offsets count UTF-16 code units, as Java strings do.
///
/// @param sourceName the name of the source, as given to [Source#of(String, String)]
/// @param line the 1-based line of the start of the range; 0 for a location without a position
/// @param column the 1-based column of the start of the range; 0 for a location without a position
/// @param startOffset the offset of the first character of the range
/// @param endOffset the offset just after the last character of the range; equal to `startOffset` for an empty range
/// @since 0.1.0
public record SourceLocation(String sourceName, int line, int column, int startOffset, int endOffset) {

    /// Creates a source location: one with a position, or with a line, a column and offsets all 0, one without
    /// ([#of(String)]).
    ///
    /// @throws NullPointerException if `sourceName` is `null`
    /// @throws IllegalArgumentException if `line` or `column` is less than 1 and they are not both 0 with both
    ///     offsets 0, if `startOffset` is negative, or if `endOffset` is less than `startOffset`
    /// @since 0.1.0
    public SourceLocation {
        requireNonNull(sourceName, "sourceName");
        var positionless = line == 0 && column == 0 && startOffset == 0 && endOffset == 0;
        if (!positionless && (line < 1 || column < 1)) {
            throw new IllegalArgumentException("line and column must be at least 1, or both 0 with both offsets 0 "
                    + "for a location without a position: " + line + ":" + column);
        }
        if (startOffset < 0 || endOffset < startOffset) {
            throw new IllegalArgumentException("invalid offsets: " + startOffset + ".." + endOffset);
        }
    }

    /// Returns a location that names the source `sourceName` and no position in it: where a host reports a problem
    /// of the whole source, or of something it names that is no source at all, such as a folder of its content
    /// (`skills/`). Its line, column and offsets are 0. The compiler never makes one: its diagnostics, an export's
    /// location and a trap's frames always have a position.
    ///
    /// @param sourceName the name of the source
    /// @return the location, without a position
    /// @throws NullPointerException if `sourceName` is `null`
    /// @since 0.1.0
    public static SourceLocation of(String sourceName) {
        return new SourceLocation(sourceName, 0, 0, 0, 0);
    }

    /// Returns whether the location has a position in its source: a line and a column, which only a location of
    /// [#of(String)] lacks.
    ///
    /// @return `true` if the location has a line and a column
    /// @since 0.1.0
    public boolean hasPosition() {
        return line > 0;
    }

    /// Returns the location in the form a diagnostic shows: `name:line:column`, or `name` alone without a position.
    ///
    /// @return the location as text
    /// @since 0.1.0
    @Override
    public String toString() {
        return hasPosition() ? sourceName + ":" + line + ":" + column : sourceName;
    }
}
