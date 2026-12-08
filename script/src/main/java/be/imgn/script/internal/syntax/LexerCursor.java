package be.imgn.script.internal.syntax;

/// A read position in a source text, shared by the [Lexer] and its literal scanners.
final class LexerCursor {

    /// Returned by [#peek(int)] past the end of the text; never a character of a valid script.
    static final char END_OF_TEXT = '\0';

    private final String text;
    private int position;

    LexerCursor(String text) {
        this.text = text;
    }

    int position() {
        return position;
    }

    boolean atEnd() {
        return position >= text.length();
    }

    /// Returns the current character, or [#END_OF_TEXT] at the end.
    char current() {
        return peek(0);
    }

    /// Returns the character `distance` positions ahead of the current one, or [#END_OF_TEXT] past the end.
    char peek(int distance) {
        var index = position + distance;
        return index < text.length() ? text.charAt(index) : END_OF_TEXT;
    }

    /// Returns the Unicode code point at the current position.
    int currentCodePoint() {
        return text.codePointAt(position);
    }

    void advance() {
        position++;
    }

    void advance(int count) {
        position += count;
    }

    boolean startsWith(String prefix) {
        return text.startsWith(prefix, position);
    }

    /// Returns the text from `start` to the current position.
    String textFrom(int start) {
        return text.substring(start, position);
    }

    SourceSpan spanFrom(int start) {
        return new SourceSpan(start, position);
    }

    static boolean isDecimalDigit(char character) {
        return character >= '0' && character <= '9';
    }

    static boolean isAsciiLetter(char character) {
        return (character >= 'a' && character <= 'z') || (character >= 'A' && character <= 'Z');
    }

    /// Returns whether `character` can continue an identifier or a number: a letter, a digit or `_`.
    static boolean isWordCharacter(char character) {
        return isAsciiLetter(character) || isDecimalDigit(character) || character == '_';
    }
}
