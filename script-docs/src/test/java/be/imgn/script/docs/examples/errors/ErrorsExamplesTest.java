package be.imgn.script.docs.examples.errors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import be.imgn.script.Engine;
import be.imgn.script.ScriptFunction;
import be.imgn.script.ScriptTrap;
import be.imgn.script.Source;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ErrorsExamplesTest {

    private final FaultLog faults = new FaultLog();

    @Test
    void theLogNamesTheEntryPointAndTheFunctionThatTrapped() {
        var vm = Engine.create().newVm(_ -> {});
        vm.load(Source.of("shop.script", """
                fn share(gold: i32, heroes: List<string>) -> i32 {
                    return gold / heroes.length;
                }
                export fn reward(gold: i32) -> i32 { return share(gold, []); }
                """));

        for (var attempt = 0; attempt < 2; attempt++) {
            faults.report(catchThrowableOfType(ScriptTrap.class, () -> vm.call("shop", "reward", 90)));
        }

        assertThat(faults.log())
                .containsExactly(
                        "shop.reward failed in share: integer division by zero",
                        "shop.reward failed in share: integer division by zero");
        assertThat(faults.faults())
                .isEqualTo(Map.of(new ScriptFunction(ScriptFunction.Kind.FUNCTION, "shop", "reward"), 2));
    }

    @Test
    void aTrapWhileLoadingIsLoggedAsADiagnosticAtItsExpression() {
        var vm = Engine.create().newVm(_ -> {});

        faults.reportLoad(catchThrowableOfType(ScriptTrap.class, () -> vm.load(Source.of("shop.script", """
                fn share(gold: i32, heroes: List<string>) -> i32 {
                    return gold / heroes.length;
                }
                print(share(90, []));
                """))));

        assertThat(faults.log()).containsExactly("""
                error[MOD01]: integer division by zero
                 --> shop.script:2:17
                  |
                2 |     return gold / heroes.length;
                  |                 ^
                """);
    }

    @Test
    void aLightTrapHasNoJavaStackTraceButTheSameScriptStack() {
        var engine = Engine.builder().lightTraps(true).build();
        var vm = engine.newVm(_ -> {});
        vm.load(Source.of("shop.script", """
                fn share(gold: i32, heroes: List<string>) -> i32 {
                    return gold / heroes.length;
                }
                export fn reward(gold: i32) -> i32 { return share(gold, []); }
                """));

        var trap = catchThrowableOfType(ScriptTrap.class, () -> vm.call("shop", "reward", 90));
        faults.report(trap);

        assertThat(trap.getStackTrace()).isEmpty();
        assertThat(trap.render()).isEqualTo("""
                shop.script:2:17: integer division by zero
                    at share (shop.script:2:17)
                    at reward (shop.script:4:45)
                """);
        assertThat(faults.log()).containsExactly("shop.reward failed in share: integer division by zero");
    }
}
