package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.ScriptStackFrame;
import org.junit.jupiter.api.Test;

class ScriptStacksTest {

    @Test
    void keepsOnlyFramesOfScriptClassLoaders() {
        var stackTrace = new StackTraceElement[] {
            new StackTraceElement("app", null, null, "be.imgn.Helper", "divide", "Helper.java", 10),
            new StackTraceElement("script:combat", null, null, "script.combat", "$initialize", "combat.script", 3),
            new StackTraceElement("script:combat", null, null, "script.combat", "update", "combat.script", 7),
            new StackTraceElement("app", null, null, "be.imgn.Game", "main", "Game.java", 20)
        };

        assertThat(ScriptStacks.scriptFrames(stackTrace))
                .containsExactly(
                        new ScriptStackFrame("combat", "combat.script", "<module initialiser>", 3),
                        new ScriptStackFrame("combat", "combat.script", "update", 7));
    }
}
