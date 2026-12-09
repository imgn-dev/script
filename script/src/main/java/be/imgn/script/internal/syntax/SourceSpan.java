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

    /// Returns the span from the start of this span to the end of `other`, or an empty span at this span's start if
    /// `other` ends before it starts, as it can when recovery leaves a statement without its last tokens.
    public SourceSpan to(SourceSpan other) {
        return new SourceSpan(start, Math.max(start, other.end));
    }
}
