package be.imgn.script;

import static java.util.Objects.requireNonNull;

/// A position in a script source: the source name, the 1-based line and column where a range starts, and the
/// character offsets of the range.
///
/// Columns and offsets count UTF-16 code units, as Java strings do.
///
/// @param sourceName the name of the source, as given to [Source#of(String, String)]
/// @param line the 1-based line of the start of the range
/// @param column the 1-based column of the start of the range
/// @param startOffset the offset of the first character of the range
/// @param endOffset the offset just after the last character of the range; equal to `startOffset` for an empty range
/// @since 0.1.0
public record SourceLocation(String sourceName, int line, int column, int startOffset, int endOffset) {

    /// Creates a source location.
    ///
    /// @throws NullPointerException if `sourceName` is `null`
    /// @throws IllegalArgumentException if `line` or `column` is less than 1, if `startOffset` is
    ///     negative, or if `endOffset` is less than `startOffset`
    /// @since 0.1.0
    public SourceLocation {
        requireNonNull(sourceName, "sourceName");
        if (line < 1 || column < 1) {
            throw new IllegalArgumentException("line and column must be at least 1: " + line + ":" + column);
        }
        if (startOffset < 0 || endOffset < startOffset) {
            throw new IllegalArgumentException("invalid offsets: " + startOffset + ".." + endOffset);
        }
    }
}
