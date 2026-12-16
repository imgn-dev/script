package be.imgn.script.internal.syntax;

import be.imgn.script.SourceLocation;
import java.util.ArrayList;
import java.util.Arrays;
import org.jspecify.annotations.Nullable;

/// The text of one script source with its name, and the table that turns character offsets into lines and columns.
public final class SourceText {

    private final String name;
    private final String text;
    private final int[] lineStartOffsets;
    private final @Nullable String[] lineTexts;

    public SourceText(String name, String text) {
        this.name = name;
        this.text = text;
        this.lineStartOffsets = computeLineStartOffsets(text);
        this.lineTexts = new String[lineStartOffsets.length];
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

    /// Returns the offset of the 1-based `line` and `column`, counted in UTF-16 code units, or `-1` if the text has
    /// no such position. The column may be one past the last character of the line, where a cursor at its end is.
    public int offsetOf(int line, int column) {
        if (line < 1 || line > lineStartOffsets.length || column < 1) {
            return -1;
        }
        var offset = lineStartOffsets[line - 1] + column - 1;
        return offset <= endOfLineText(line) ? offset : -1;
    }

    /// Returns the text of the 1-based `line` without its line terminator.
    ///
    /// Each line's text is created once and shared by every caller, so that diagnostics on one line share one
    /// string and the line texts together are never larger than the source.
    public String lineText(int line) {
        var lineText = lineTexts[line - 1];
        if (lineText == null) {
            lineText = text.substring(lineStartOffsets[line - 1], endOfLineText(line));
            lineTexts[line - 1] = lineText;
        }
        return lineText;
    }

    /// The text of a line ends before its terminator: `\n`, `\r\n` or a lone `\r`. The last line has none.
    private int endOfLineText(int line) {
        if (line == lineStartOffsets.length) {
            return text.length();
        }
        var end = lineStartOffsets[line];
        if (text.charAt(end - 1) == '\n') {
            end--;
        }
        if (end > lineStartOffsets[line - 1] && text.charAt(end - 1) == '\r') {
            end--;
        }
        return end;
    }

    /// A line ends at `\n`, at `\r\n`, or at a lone `\r` (`docs/language/03-lexical-structure.md` 3.1).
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
