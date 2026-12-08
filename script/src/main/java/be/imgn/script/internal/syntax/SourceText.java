package be.imgn.script.internal.syntax;

import be.imgn.script.SourceLocation;
import java.util.ArrayList;
import java.util.Arrays;

/// The text of one script source with its name, and the table that turns character offsets into lines and columns.
public final class SourceText {

    private final String name;
    private final String text;
    private final int[] lineStartOffsets;

    public SourceText(String name, String text) {
        this.name = name;
        this.text = text;
        this.lineStartOffsets = computeLineStartOffsets(text);
    }

    public String name() {
        return name;
    }

    public String text() {
        return text;
    }

    public int length() {
        return text.length();
    }

    /// Returns the 1-based line that contains `offset`. An offset at the end of the text belongs to the last line.
    public int lineOf(int offset) {
        var searchResult = Arrays.binarySearch(lineStartOffsets, offset);
        if (searchResult >= 0) {
            return searchResult + 1;
        }
        // binarySearch returns -(insertionPoint) - 1; the line is the one that starts before the insertion point.
        var insertionPoint = -searchResult - 1;
        return insertionPoint;
    }

    /// Returns the 1-based column of `offset` on its line, counted in UTF-16 code units.
    public int columnOf(int offset) {
        var line = lineOf(offset);
        return offset - lineStartOffsets[line - 1] + 1;
    }

    /// Returns the public location of `span` in this source.
    public SourceLocation locationOf(SourceSpan span) {
        return new SourceLocation(name, lineOf(span.start()), columnOf(span.start()), span.start(), span.end());
    }

    /// A line ends at `\n`, at `\r\n`, or at a lone `\r` (LANGUAGE.md 3.1).
    private static int[] computeLineStartOffsets(String text) {
        var starts = new ArrayList<Integer>();
        starts.add(0);
        for (var offset = 0; offset < text.length(); offset++) {
            var character = text.charAt(offset);
            var isLoneCarriageReturn =
                    character == '\r' && (offset + 1 == text.length() || text.charAt(offset + 1) != '\n');
            if (character == '\n' || isLoneCarriageReturn) {
                starts.add(offset + 1);
            }
        }
        return starts.stream().mapToInt(Integer::intValue).toArray();
    }
}
