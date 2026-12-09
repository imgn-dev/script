package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class DiagnosticRenderingTest {

    @Test
    void rendersTheHeaderLocationSourceLineAndCarets() {
        var diagnostic = diagnostic("    let total = base + bonus;", 12, 17, 12);

        assertThat(diagnostic.render()).isEqualTo("""
                        error[E0202]: operator '+' cannot be applied to 'i32' and 'f32'
                          --> combat.script:12:17
                           |
                        12 |     let total = base + bonus;
                           |                 ^^^^^^^^^^^^
                        """);
    }

    @Test
    void anEmptySpanGetsOneCaret() {
        assertThat(caretLine(diagnostic("print(1)", 1, 9, 0))).isEqualTo("  |         ^");
    }

    @Test
    void aSpanReachingPastTheLineIsClippedToTheLineEnd() {
        assertThat(caretLine(diagnostic("let x = {", 1, 9, 40))).isEqualTo("  |         ^");
        assertThat(caretLine(diagnostic("let s = \"abc", 1, 9, 40))).isEqualTo("  |         ^^^^");
    }

    @Test
    void tabsBeforeTheColumnAreCopiedSoTheCaretsLineUp() {
        assertThat(caretLine(diagnostic("\tprint(x);", 1, 8, 1))).isEqualTo("  | \t      ^");
    }

    @Test
    void aCharacterOutsideTheBasicMultilingualPlaneIsPaddedAndMarkedOnce() {
        var line = "\"😀\" + 1";

        assertThat(caretLine(diagnostic(line, 1, 6, 1))).isEqualTo("  |     ^");
        assertThat(caretLine(diagnostic(line, 1, 2, 2))).isEqualTo("  |  ^");
    }

    @Test
    void theGutterIsAsWideAsTheLineNumber() {
        var rendered = diagnostic("x", 1234, 1, 1).render();

        assertThat(rendered).contains("    --> combat.script:1234:1\n     |\n1234 | x\n     | ^\n");
    }

    @Test
    void aLongLineIsShownAsAWindowAroundTheColumn() {
        var line = "a".repeat(10_000);

        var atStart = diagnostic(line, 1, 1, 1);
        assertThat(sourceLine(atStart)).isEqualTo("1 | " + "a".repeat(120) + "...");
        assertThat(caretLine(atStart)).isEqualTo("  | ^");

        var inMiddle = diagnostic(line, 1, 5_001, 1);
        assertThat(sourceLine(inMiddle)).isEqualTo("1 | ..." + "a".repeat(120) + "...");
        assertThat(caretLine(inMiddle)).isEqualTo("  | " + " ".repeat(3 + 60) + "^");

        var atEnd = diagnostic(line, 1, 10_001, 0);
        assertThat(sourceLine(atEnd)).isEqualTo("1 | ..." + "a".repeat(120));
        assertThat(caretLine(atEnd)).isEqualTo("  | " + " ".repeat(3 + 120) + "^");
    }

    @Test
    void aWindowNeverCutsASurrogatePairInHalf() {
        var smiley = "😀";
        var line = smiley.repeat(5_000);

        var rendered = sourceLine(diagnostic(line, 1, 5_002, 1));

        assertThat(rendered).startsWith("1 | ..." + smiley).endsWith(smiley + "...");
    }

    private static Diagnostic diagnostic(String line, int lineNumber, int column, int length) {
        var lineStart = 1_000;
        var start = lineStart + column - 1;
        return new Diagnostic(
                Diagnostic.Severity.ERROR,
                "E0202",
                "operator '+' cannot be applied to 'i32' and 'f32'",
                new SourceLocation("combat.script", lineNumber, column, start, start + length),
                line);
    }

    private static String sourceLine(Diagnostic diagnostic) {
        return diagnostic.render().lines().toList().get(3);
    }

    private static String caretLine(Diagnostic diagnostic) {
        return diagnostic.render().lines().toList().get(4);
    }
}
