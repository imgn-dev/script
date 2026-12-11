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
