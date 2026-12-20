package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/// Diagnostics a host reports without a position: of a whole source ([SourceLocation#of(String)]) or of the whole
/// program, without a location.
class PositionlessDiagnosticTest {

    private static final Source SKILLS = Source.of("skills/fire.script", "export const COST = 3;\n");

    @Test
    void eachFormPrintsWhatItHas() {
        var positioned =
                Diagnostic.error(new SourceLocation("skills/fire.script", 1, 14, 13, 17), "C0001", "bad", SKILLS);
        var ofSource = Diagnostic.error("skills/", "C0021", "no module defines the skill 'hew'");
        var ofProgram = Diagnostic.error("C0020", "the content defines no hero");

        assertThat(positioned).hasToString("skills/fire.script:1:14: error C0001: bad");
        assertThat(ofSource).hasToString("skills/: error C0021: no module defines the skill 'hew'");
        assertThat(ofProgram).hasToString("error C0020: the content defines no hero");
        assertThat(ofSource.location()).isEqualTo(SourceLocation.of("skills/"));
        assertThat(ofSource.sourceLine()).isEmpty();
        assertThat(ofProgram.location()).isNull();
        assertThat(ofProgram.sourceLine()).isEmpty();
    }

    @Test
    void renderingShowsTheSourceNameAloneOrTheHeaderAlone() {
        assertThat(Diagnostic.error("skills/", "C0021", "no module defines the skill 'hew'")
                        .render())
                .isEqualTo("""
                        error[C0021]: no module defines the skill 'hew'
                         --> skills/
                        """);
        assertThat(Diagnostic.error("C0020", "the content defines no hero").render())
                .isEqualTo("error[C0020]: the content defines no hero\n");
    }

    @Test
    void aLocationWithoutAPositionInASourceGivesAnErrorWithoutASourceLine() {
        var error = Diagnostic.error(SourceLocation.of("skills/fire.script"), "C0022", "no constant 'RANGE'", SKILLS);

        assertThat(error).hasToString("skills/fire.script: error C0022: no constant 'RANGE'");
        assertThat(error.sourceLine()).isEmpty();
    }

    @Test
    void sourceOrderPutsTheProgramFirstThenEachSourceWholeSourceFirst() {
        var atStartOfA = positioned("a.script", 0, "A0");
        var laterInA = positioned("a.script", 9, "A9");
        var wholeA = Diagnostic.error("a.script", "AW", "whole of a");
        var atStartOfB = positioned("b.script", 0, "B0");
        var wholeB = Diagnostic.error("b.script", "BW", "whole of b");
        var program = Diagnostic.error("P", "the whole program");
        var secondProgram = Diagnostic.error("P2", "the whole program again");
        var diagnostics =
                new ArrayList<>(List.of(laterInA, atStartOfB, atStartOfA, wholeB, program, wholeA, secondProgram));

        diagnostics.sort(Diagnostic.sourceOrder());

        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly("P", "P2", "AW", "A0", "A9", "BW", "B0");
    }

    @Test
    void aLocationWithoutAPositionHasNoLineNorColumn() {
        var location = SourceLocation.of("skills/");

        assertThat(location.hasPosition()).isFalse();
        assertThat(location.line()).isZero();
        assertThat(location.column()).isZero();
        assertThat(location).hasToString("skills/");
        assertThat(new SourceLocation("a.script", 2, 3, 4, 5).hasPosition()).isTrue();
        assertThat(new SourceLocation("a.script", 2, 3, 4, 5)).hasToString("a.script:2:3");
        assertThatThrownBy(() -> new SourceLocation("a.script", 0, 0, 4, 5))
                .isExactlyInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SourceLocation("a.script", 0, 1, 0, 0))
                .isExactlyInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aDiagnosticWithoutAPositionHasNoSourceLine() {
        assertThatThrownBy(() -> new Diagnostic(Diagnostic.Severity.ERROR, "C1", "m", null, "line"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("a diagnostic without a position has no source line");
        assertThatThrownBy(() -> new Diagnostic(Diagnostic.Severity.ERROR, "C1", "m", SourceLocation.of("a"), "x"))
                .isExactlyInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Diagnostic.error(" ", "m")).isExactlyInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Diagnostic.error("a", "C1", " ")).isExactlyInstanceOf(IllegalArgumentException.class);
    }

    private static Diagnostic positioned(String sourceName, int startOffset, String code) {
        return new Diagnostic(
                Diagnostic.Severity.ERROR,
                code,
                "message",
                new SourceLocation(sourceName, 1, startOffset + 1, startOffset, startOffset + 1),
                "line");
    }
}
