package be.imgn.script.internal.syntax;

/// A range of characters in a [SourceText], from `start` (inclusive) to `end` (exclusive), in UTF-16 code units.
///
/// @param start the offset of the first character
/// @param end the offset just after the last character; equal to `start` for an empty span
public record SourceSpan(int start, int end) {

    public SourceSpan {
        if (start < 0 || end < start) {
            throw new IllegalArgumentException("invalid span: " + start + ".." + end);
        }
    }

    /// Returns an empty span at `offset`, used for things that are missing, such as an expected `;`.
    public static SourceSpan emptyAt(int offset) {
        return new SourceSpan(offset, offset);
    }

    /// Returns the span from the start of this span to the end of `other`.
    public SourceSpan to(SourceSpan other) {
        return new SourceSpan(start, other.end);
    }
}
