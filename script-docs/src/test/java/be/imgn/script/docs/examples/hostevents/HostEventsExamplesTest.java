package be.imgn.script.docs.examples.hostevents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.ScriptTrap;
import be.imgn.script.Source;
import be.imgn.script.TrapKind;
import be.imgn.script.Vm;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class HostEventsExamplesTest {

    private final List<String> printed = new ArrayList<>();
    private final Vm vm = Combat.engine().newVm(printed::add);
    private final Combat combat = new Combat(vm);

    @Test
    void theHandlersSoftenTheBlowInOrder() {
        vm.load(Source.of("armor.script", "on combat.hit(hit) { hit.reduce(3); }"));
        vm.load(Source.of("shield.script", "on combat.hit(hit) { hit.reduce(hit.damage() / 2); }"));

        assertThat(combat.strike("Oksana", 12)).isEqualTo(5);
    }

    @Test
    void withoutAListenerTheOtherHandlersRunThenTheFirstTrapIsThrown() {
        vm.load(Source.of("armor.script", "on combat.hit(hit) { hit.reduce(100 / (hit.damage() - 12)); }"));
        vm.load(Source.of("curse.script", "on combat.hit(hit) { hit.reduce(1 / (hit.damage() - 12)); }"));
        vm.load(Source.of("log.script", "on combat.hit(hit) { print(\"${hit.damage()}\"); }"));

        assertThatThrownBy(() -> combat.strike("Oksana", 12)).isInstanceOfSatisfying(ScriptTrap.class, trap -> {
            assertThat(trap.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
            assertThat(trap.subscriber()).contains("armor");
            assertThat(trap.getSuppressed()).singleElement().isInstanceOf(ScriptTrap.class);
        });
        assertThat(printed).containsExactly("12");
    }

    @Test
    void theListenerDisablesAModuleAtItsThirdFault() {
        vm.load(Source.of("bounty.script", """
                let bonus = ["Wolf hunt": 5];
                on quest.completed(quest, reward) {
                    print("${quest} pays ${reward + bonus[quest]}");
                }
                """));
        combat.forgiveTraps();

        for (var quest : List.of("Wolf hunt", "Lost ring", "Old mill", "Bandit camp", "Dark tower")) {
            combat.complete(quest, 10);
        }

        assertThat(combat.faults())
                .containsExactly(
                        "quest.completed: key not found",
                        "quest.completed: key not found",
                        "quest.completed: key not found");
        assertThat(vm.faultCount("bounty")).isEqualTo(3);
        assertThat(vm.isModuleEnabled("bounty")).isFalse();
        assertThat(printed).containsExactly("Wolf hunt pays 15");
    }
}
