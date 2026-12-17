package be.imgn.script.docs.examples.reloading;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.Engine;
import be.imgn.script.ScriptTrap;
import be.imgn.script.Source;
import be.imgn.script.TrapKind;
import be.imgn.script.Vm;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntSupplier;
import org.junit.jupiter.api.Test;

class ReloadingExamplesTest {

    private final List<String> printed = new ArrayList<>();
    private final Vm vm = Engine.create().newVm(printed::add);
    private final Workshop workshop = new Workshop(vm);

    @Test
    void anEditedPatrolRestartsAndKeepsItsRounds() {
        vm.load(Source.of("watch.script", Workshop.script("watch.script")));
        vm.call("watch", "begin");
        vm.advance(1.0f);

        workshop.fileChanged("watch.script", Workshop.script("watch-v2.script"));
        vm.advance(1.0f);

        assertThat(workshop.log()).containsExactly("reloaded: coroutine 'watch.patrol' was edited");
        assertThat(printed)
                .containsExactly(
                        "Ostap walks round 1",
                        "Ostap walks round 2",
                        "Ostap guards the gate, round 3",
                        "The bell rings");
    }

    @Test
    void aReloadThatDoesNotCompileLeavesTheOldVersionRunning() {
        vm.load(Source.of("shop.script", "var sold = 0; export fn sell() -> i32 { sold += 1; return sold; }"));
        var sell = vm.function("shop", "sell", IntSupplier.class);
        assertThat(sell.getAsInt()).isEqualTo(1);

        workshop.fileChanged("shop.script", "var sold = 0; export fn sell() -> i32 { sold += 1; return sold }");

        assertThat(workshop.log()).singleElement().asString().contains("error E0");
        assertThat(sell.getAsInt()).isEqualTo(2);
    }

    @Test
    void aTrapInANewInitialiserRollsTheReloadBack() {
        vm.load(Source.of("shop.script", "var sold = 0; export fn sell() -> i32 { sold += 1; return sold; }"));
        var sell = vm.function("shop", "sell", IntSupplier.class);
        assertThat(sell.getAsInt()).isEqualTo(1);

        workshop.fileChanged("shop.script", """
                var sold = 0;
                var zero = 0;
                var price = 10 / zero;
                export fn sell() -> i32 { sold += 10; return sold; }
                """);

        assertThat(workshop.log()).containsExactly("rolled back: integer division by zero");
        assertThat(sell.getAsInt()).isEqualTo(2);
    }

    @Test
    void aHandleRunsTheNewVersionAfterAReload() {
        vm.load(Source.of("shop.script", "var sold = 0; export fn sell() -> i32 { sold += 1; return sold; }"));
        var sell = vm.function("shop", "sell", IntSupplier.class);
        assertThat(sell.getAsInt()).isEqualTo(1);

        workshop.fileChanged("shop.script", "var sold = 0; export fn sell() -> i32 { sold += 10; return sold; }");

        assertThat(sell.getAsInt()).isEqualTo(11);
    }

    @Test
    void aTransactionThatTrapsLeavesNoTrace() {
        vm.load(Source.of("shop.script", """
                var sold = 0;
                export fn sell(count: i32) -> i32 {
                    sold += count;
                    return 100 / (5 - sold);
                }
                """));

        assertThat(workshop.tryOut(() -> vm.call("shop", "sell", 2))).isTrue();
        assertThat(workshop.tryOut(() -> vm.call("shop", "sell", 3))).isFalse();

        assertThat(workshop.log()).containsExactly("undone: integer division by zero");
        assertThat(vm.evaluateInModule("shop", "sold")).isEqualTo(2);
    }

    @Test
    void aDisabledModuleIsNotReloadedUntilItIsEnabled() {
        vm.load(Source.of("shop.script", "export fn sell() -> i32 { return 1; }"));
        vm.disableModule("shop");

        assertThatThrownBy(() -> vm.call("shop", "sell"))
                .isInstanceOfSatisfying(
                        ScriptTrap.class, trap -> assertThat(trap.kind()).isEqualTo(TrapKind.MODULE_DISABLED));
        assertThatThrownBy(() -> vm.reload(List.of(Source.of("shop.script", "export fn sell() -> i32 { return 2; }"))))
                .isInstanceOf(IllegalStateException.class);

        vm.enableModule("shop");
        vm.reload(List.of(Source.of("shop.script", "export fn sell() -> i32 { return 2; }")));
        assertThat(vm.call("shop", "sell")).isEqualTo(2);
    }
}
