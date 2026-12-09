package be.imgn.script.testsuite.fixtures;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import be.imgn.script.Engine;
import be.imgn.script.ScriptStackFrame;
import be.imgn.script.ScriptTrap;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.TrapKind;
import be.imgn.script.Vm;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/// The traps of exceptions thrown by Java methods and constructors that scripts call (milestone 3 design 6.1, 7.5):
/// the exception is the trap's cause, and the trap's script stack trace is that of the call, whatever the
/// exception's own stack trace; a trap thrown through a Java call passes through it unchanged.
class JavaCallTrapsTest {

    private final List<String> printed = new ArrayList<>();
    private final Engine engine = Engine.builder()
            .declareClass(Failing.class)
            .declareClass(Counter.class)
            .build();
    private final Vm vm = engine.newVm(printed::add);

    @Test
    void anExceptionWithoutAStackTraceThrownDeepInJavaTrapsAtTheCall() {
        var trap = catchThrowableOfType(
                ScriptTrap.class,
                () -> vm.load(Source.of(
                        "deep.script",
                        "let failing = new Failing();\nfn dig() {\n    failing\n        .failDeep(200);\n}\ndig();")));

        assertThat(trap.kind()).isEqualTo(TrapKind.JAVA_EXCEPTION);
        assertThat(trap.getCause())
                .isInstanceOfSatisfying(
                        Failing.StacklessException.class,
                        cause -> assertThat(cause.getStackTrace()).isEmpty());
        assertThat(trap.scriptStackTrace())
                .containsExactly(
                        new ScriptStackFrame("deep", "deep.script", "dig", 4),
                        new ScriptStackFrame("deep", "deep.script", "<module initialiser>", 6));
    }

    @Test
    void anExceptionOfAConstructorIsTheTrapsCause() {
        var trap = catchThrowableOfType(
                ScriptTrap.class, () -> vm.load(Source.of("make.script", "print(1);\nnew Failing(\"broken\");")));

        assertThat(trap.kind()).isEqualTo(TrapKind.JAVA_EXCEPTION);
        assertThat(trap.getCause())
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("broken");
        assertThat(trap.scriptStackTrace().getFirst().line()).isEqualTo(2);
        assertThat(printed).containsExactly("1");
    }

    @Test
    void aTrapThrownThroughAJavaCallPassesThroughUnchanged() {
        vm.load(Source.of("bomb.script", "export fn explode() {\n    let zero = 0;\n    print(1 / zero);\n}"));
        var failing = new Failing((module, function) -> vm.call(module, function));
        vm.defineVariable("failing", ScriptType.of(Failing.class), failing);

        var trap = catchThrowableOfType(
                ScriptTrap.class, () -> vm.load(Source.of("game.script", "failing.callBack(\"bomb\", \"explode\");")));

        assertThat(trap.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
        assertThat(trap.getCause()).isNull();
        assertThat(trap.moduleName()).isEqualTo("bomb");
        assertThat(trap.scriptStackTrace().getFirst())
                .isEqualTo(new ScriptStackFrame("bomb", "bomb.script", "explode", 3));
    }
}
