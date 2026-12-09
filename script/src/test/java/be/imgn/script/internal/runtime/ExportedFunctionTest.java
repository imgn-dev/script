package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import be.imgn.script.ScriptTrap;
import be.imgn.script.Source;
import be.imgn.script.TrapKind;
import be.imgn.script.internal.compiler.Compiler;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodType;
import java.util.function.IntBinaryOperator;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;

/// The internal lookup of exported functions that Java tests and the benchmark use (design 10).
class ExportedFunctionTest {

    private final VmRuntime runtime = new VmRuntime(_ -> {});

    @Test
    void anExportedFunctionCanBeCalled() {
        install("export fn add(a: i32, b: i32) -> i32 { return a + b; }");

        var add = runtime.exportedFunction("game", "add", MethodType.methodType(int.class, int.class, int.class));

        assertThat(MethodHandleProxies.asInterfaceInstance(IntBinaryOperator.class, add)
                        .applyAsInt(2, 3))
                .isEqualTo(5);
    }

    @Test
    void onlyExportedFunctionsOfInstalledModulesAreFound() {
        install("fn hidden() { }\nexport fn shown(x: f32) -> f32 { return x; }");
        var unitType = MethodType.methodType(void.class);

        assertThatThrownBy(() -> runtime.exportedFunction("game", "hidden", unitType))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("module 'game' has no exported function 'hidden' of type ()void");
        assertThatThrownBy(() -> runtime.exportedFunction("game", "missing", unitType))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> runtime.exportedFunction("game", "shown", MethodType.methodType(int.class, int.class)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> runtime.exportedFunction("game", "$initialize", unitType))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("the module initialiser is not a function");
        assertThatThrownBy(() -> runtime.exportedFunction("other", "shown", unitType))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("no module named 'other' is installed");
    }

    @Test
    void aStackOverflowInACallBecomesATrap() {
        install("export fn down(n: i32) -> i32 { return down(n + 1) + 1; }");
        var down = runtime.exportedFunction("game", "down", MethodType.methodType(int.class, int.class));

        var function = MethodHandleProxies.asInterfaceInstance(IntUnaryOperator.class, down);

        var trap = catchThrowableOfType(ScriptTrap.class, () -> function.applyAsInt(0));

        assertThat(trap.kind()).isEqualTo(TrapKind.CALL_DEPTH_EXCEEDED);
        assertThat(trap.getCause()).isInstanceOf(StackOverflowError.class);
        assertThat(trap.scriptStackTrace())
                .isNotEmpty()
                .allSatisfy(frame -> assertThat(frame.functionName()).isEqualTo("down"));
    }

    private void install(String text) {
        runtime.install(Compiler.compile(Source.of("game.script", text), "game"));
    }
}
