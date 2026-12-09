package be.imgn.script.internal.syntax;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SourceTextTest {

    @Test
    void linesAndColumnsAreOneBased() {
        var source = new SourceText("test.script", "ab\ncd\n\nef");

        assertThat(source.lineOf(0)).isEqualTo(1);
        assertThat(source.columnOf(0)).isEqualTo(1);
        assertThat(source.lineOf(1)).isEqualTo(1);
        assertThat(source.columnOf(1)).isEqualTo(2);
        assertThat(source.lineOf(3)).isEqualTo(2);
        assertThat(source.columnOf(4)).isEqualTo(2);
        assertThat(source.lineOf(6)).isEqualTo(3);
        assertThat(source.lineOf(7)).isEqualTo(4);
        assertThat(source.columnOf(8)).isEqualTo(2);
    }

    @Test
    void theEndOfTheTextBelongsToTheLastLineEvenWithoutAFinalNewline() {
        var source = new SourceText("test.script", "ab\ncd");

        assertThat(source.lineOf(5)).isEqualTo(2);
        assertThat(source.columnOf(5)).isEqualTo(3);
    }

    @Test
    void aCarriageReturnBeforeTheLineFeedCountsAsACharacterOfItsLine() {
        var source = new SourceText("test.script", "ab\r\ncd");

        assertThat(source.lineOf(2)).isEqualTo(1);
        assertThat(source.columnOf(2)).isEqualTo(3);
        assertThat(source.lineOf(4)).isEqualTo(2);
        assertThat(source.columnOf(4)).isEqualTo(1);
    }

    @Test
    void aLoneCarriageReturnEndsALineToo() {
        var source = new SourceText("test.script", "ab\rcd\r\nef");

        assertThat(source.lineOf(3)).isEqualTo(2);
        assertThat(source.columnOf(3)).isEqualTo(1);
        assertThat(source.lineOf(7)).isEqualTo(3);
    }

    @Test
    void locationCarriesNameLineColumnAndOffsets() {
        var source = new SourceText("combat.script", "x\nprint(1);");

        var location = source.locationOf(new SourceSpan(2, 7));

        assertThat(location.sourceName()).isEqualTo("combat.script");
        assertThat(location.line()).isEqualTo(2);
        assertThat(location.column()).isEqualTo(1);
        assertThat(location.startOffset()).isEqualTo(2);
        assertThat(location.endOffset()).isEqualTo(7);
    }

    @Test
    void lineTextsExcludeEveryKindOfLineTerminator() {
        var source = new SourceText("test.script", "ab\r\ncd\ref\n\ngh");

        assertThat(source.lineText(1)).isEqualTo("ab");
        assertThat(source.lineText(2)).isEqualTo("cd");
        assertThat(source.lineText(3)).isEqualTo("ef");
        assertThat(source.lineText(4)).isEmpty();
        assertThat(source.lineText(5)).isEqualTo("gh");
    }

    @Test
    void aLineTextIsCreatedOnceAndShared() {
        var source = new SourceText("test.script", "print(x);\nprint(y);");

        assertThat(source.lineText(2)).isSameAs(source.lineText(2));
    }

    @Test
    void theLastLineAfterAFinalLineFeedIsEmpty() {
        var source = new SourceText("test.script", "x\n");

        assertThat(source.lineText(2)).isEmpty();
    }
}
