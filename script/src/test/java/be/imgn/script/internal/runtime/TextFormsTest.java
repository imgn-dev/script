package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.internal.runtime.support.TextForms;
import org.junit.jupiter.api.Test;

/// The text forms of collections and of their `string` elements (milestone 5 design 1.6).
class TextFormsTest {

    @Test
    void quotesAStringAsALiteralWouldBeWritten() {
        assertThat(TextForms.quoted("plain")).isEqualTo("\"plain\"");
        assertThat(TextForms.quoted("")).isEqualTo("\"\"");
        assertThat(TextForms.quoted("say \"hi\" \\ $5")).isEqualTo("\"say \\\"hi\\\" \\\\ \\$5\"");
        assertThat(TextForms.quoted("a\nb\rc\td\0e")).isEqualTo("\"a\\nb\\rc\\td\\0e\"");
    }

    @Test
    void writesOtherControlCharactersAsCodeEscapesInUppercaseHexadecimal() {
        assertThat(TextForms.quoted("\u0001\u001B\u007F")).isEqualTo("\"\\u{1}\\u{1B}\\u{7F}\"");
        assertThat(TextForms.quoted("\u00E9\u0080\uD83D\uDE00")).isEqualTo("\"\u00E9\u0080\uD83D\uDE00\"");
    }

    /// A quoted string cut to a room keeps whole escapes and surrogate pairs, and says whether its closing quote
    /// fit.
    @Test
    void appendsAsMuchOfAQuotedStringAsFitsItsRoom() {
        var text = new StringBuilder(">");

        assertThat(TextForms.appendQuoted(text, "a\tb", 5)).isFalse();
        assertThat(text).hasToString(">\"a\\tb");
        assertThat(TextForms.appendQuoted(text.delete(1, text.length()), "a\tb", 6))
                .isTrue();
        assertThat(text).hasToString(">\"a\\tb\"");
        assertThat(TextForms.appendQuoted(text.delete(1, text.length()), "a\tb", 3))
                .isFalse();
        assertThat(text).hasToString(">\"a");
        assertThat(TextForms.appendQuoted(text.delete(1, text.length()), "a😀", 3))
                .isFalse();
        assertThat(text).hasToString(">\"a");
        assertThat(TextForms.appendQuoted(text.delete(1, text.length()), "a😀", 4))
                .isFalse();
        assertThat(text).hasToString(">\"a😀");
        assertThat(TextForms.appendQuoted(text.delete(1, text.length()), "a\u001B", 7))
                .isFalse();
        assertThat(text).hasToString(">\"a");
        assertThat(TextForms.appendQuoted(text.delete(1, text.length()), "", 0)).isFalse();
        assertThat(text).hasToString(">");
        // A lone surrogate is written as it is, as quoted writes it.
        assertThat(TextForms.appendQuoted(text.delete(1, text.length()), "\uD83D", 3))
                .isTrue();
        assertThat(text).hasToString(">" + TextForms.quoted("\uD83D"));
    }

    @Test
    void writesNullUnquoted() {
        assertThat(TextForms.quoted(null)).isEqualTo("null");
    }

    @Test
    void joinsTheTextFormsOfAListsElements() {
        assertThat(TextForms.list(new String[] {"1", "\"a\"", "[]"})).isEqualTo("[1, \"a\", []]");
        assertThat(TextForms.list(new String[] {"x"})).isEqualTo("[x]");
        assertThat(TextForms.list(new String[0])).isEqualTo("[]");
    }

    @Test
    void joinsTheTextFormsOfAMapsEntries() {
        assertThat(TextForms.map(new String[] {"1", "2"}, new String[] {"a", "[:]"}))
                .isEqualTo("[1: a, 2: [:]]");
        assertThat(TextForms.map(new String[0], new String[0])).isEqualTo("[:]");
    }
}
