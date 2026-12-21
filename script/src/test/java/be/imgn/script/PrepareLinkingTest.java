package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.EnumSource;

/// `Vm.prepare()` links every instruction of the installed modules without running any script code or host
/// function (`docs/design/05-20-allocation-and-preparation.md` 5.20.4): the calls made after it, whether their
/// instructions ran before or not, behave and trap as they would without it, with the same script frames.
@ParameterizedClass
@EnumSource(Metering.class)
class PrepareLinkingTest {

    private static final String RULES = """
            export fn heal(hp: i32) -> i32 {
                if hp > 100 { return check(hp); }
                return hp;
            }
            """;

    private static final String GAME = """
            import rules;
            export fn strike(hp: i32) -> i32 {
                if hp < 0 { return 0; }
                return check(hp) + rules.heal(hp + 100);
            }
            export fn ward(hp: i32) -> i32 {
                return check(hp);
            }
            print(ward(1) + strike(-1));
            """;

    private final AtomicInteger checks = new AtomicInteger();
    private final List<String> printed = new ArrayList<>();
    private final Vm vm;

    PrepareLinkingTest(Metering metering) {
        vm = metering.builder()
                .defineFunction("check", IntUnaryOperator.class, value -> {
                    checks.incrementAndGet();
                    if (value < 0 || value == 666) {
                        throw new HostFunctionException("no monster has " + value + " health");
                    }
                    return value;
                })
                .build()
                .newVm(printed::add);
        vm.load(Source.of("rules.script", RULES));
        vm.load(Source.of("game.script", GAME));
    }

    @Test
    void prepareRunsNoScriptCodeAndNoHostFunction() {
        assertThat(checks).hasValue(1);

        vm.prepare();
        vm.prepare();

        assertThat(checks).hasValue(1);
        assertThat(printed).containsExactly("1");
    }

    @Test
    void callsAfterPrepareRunTheirHostFunctionsAndOtherModulesFunctions() {
        vm.prepare();
        var strike = vm.function("game", "strike", IntUnaryOperator.class);
        var ward = vm.function("game", "ward", IntUnaryOperator.class);

        // `ward`'s call of `check` ran in the initialiser, `strike`'s branch never did.
        assertThat(ward.applyAsInt(7)).isEqualTo(7);
        assertThat(strike.applyAsInt(5)).isEqualTo(5 + 105);
        assertThat(checks).hasValue(4);
    }

    @Test
    void aTrapAfterPrepareHasTheSameKindAndScriptFrames() {
        vm.prepare();
        var strike = vm.function("game", "strike", IntUnaryOperator.class);

        var trap = catchThrowableOfType(ScriptTrap.class, () -> strike.applyAsInt(566));

        assertThat(trap.kind()).isEqualTo(TrapKind.JAVA_EXCEPTION);
        assertThat(trap.getMessage()).contains("no monster has 666 health");
        assertThat(trap.scriptStackTrace())
                .map(ScriptStackFrame::toString)
                .containsExactly("heal (rules.script:2:26)", "strike (game.script:4:24)");
    }

    @Test
    void aModuleReloadedAfterPrepareIsLinkedByTheNextPrepare() {
        vm.prepare();
        vm.reload(List.of(Source.of("rules.script", RULES.replace("hp > 100", "hp > 50"))));

        vm.prepare();

        assertThat(checks).hasValue(1);
        assertThat(vm.function("game", "strike", IntUnaryOperator.class).applyAsInt(5))
                .isEqualTo(5 + 105);
        assertThat(checks).hasValue(3);
    }
}
