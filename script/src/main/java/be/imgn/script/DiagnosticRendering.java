package be.imgn.script;

/// Renders a [Diagnostic] in the multi-line form of [Diagnostic#render()].
final class DiagnosticRendering {

    /// The most code units of a source line shown; longer lines are cut to a window around the problem.
    private static final int WINDOW_WIDTH = 120;

    private static final String CUT_MARK = "...";

    private DiagnosticRendering() {}

    static String render(Diagnostic diagnostic) {
        var header = diagnostic.severity().label() + "[" + diagnostic.code() + "]: " + diagnostic.message() + "\n";
        var location = diagnostic.location();
        if (location == null) {
            return header;
        }
        if (!location.hasPosition()) {
            return header + " --> " + location + "\n";
        }
        var line = diagnostic.sourceLine();
        var lineNumber = Integer.toString(location.line());
        var gutter = " ".repeat(lineNumber.length());
        // A diagnostic at a line terminator or at the end of the text has a column just past the line's text.
        var start = Math.min(location.column() - 1, line.length());
        var end = Math.min(line.length(), start + location.endOffset() - location.startOffset());
        var window = Window.around(line, start);
        return header
                + gutter + "--> " + location + "\n"
                + gutter + " |\n"
                + lineNumber + " | " + window.text(line) + "\n"
                + gutter + " | " + window.padding(line, start) + carets(line, start, Math.min(end, window.end()))
                + "\n";
    }

    /// One caret per code point of the marked text, at least one, so that a missing token still gets a mark.
    private static String carets(String line, int start, int end) {
        var codePoints = start < end ? line.codePointCount(start, end) : 0;
        return "^".repeat(Math.max(1, codePoints));
    }

    /// The part of a source line that is shown, as offsets into the line.
    private record Window(int start, int end) {

        static Window around(String line, int column) {
            if (line.length() <= WINDOW_WIDTH) {
                return new Window(0, line.length());
            }
            var start = Math.max(0, Math.min(column - WINDOW_WIDTH / 2, line.length() - WINDOW_WIDTH));
            var end = start + WINDOW_WIDTH;
            // Never cut a surrogate pair in half: the shown text would start or end with half a character.
            if (start > 0 && Character.isLowSurrogate(line.charAt(start))) {
                start++;
            }
            if (end < line.length() && Character.isLowSurrogate(line.charAt(end))) {
                end--;
            }
            return new Window(Math.min(start, column), end);
        }

        String text(String line) {
            return (start > 0 ? CUT_MARK : "") + line.substring(start, end) + (end < line.length() ? CUT_MARK : "");
        }

        /// One space per code point between the window's start and the column, tabs copied, so that the carets line
        /// up under the text in a terminal.
        String padding(String line, int column) {
            var padding = new StringBuilder(start > 0 ? " ".repeat(CUT_MARK.length()) : "");
            line.substring(start, column)
                    .codePoints()
                    .forEach(codePoint -> padding.append(codePoint == '\t' ? '\t' : ' '));
            return padding.toString();
        }
    }
}
