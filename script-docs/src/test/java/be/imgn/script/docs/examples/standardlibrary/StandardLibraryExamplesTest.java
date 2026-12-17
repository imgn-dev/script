package be.imgn.script.docs.examples.standardlibrary;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.Source;
import java.util.function.IntSupplier;
import org.junit.jupiter.api.Test;

class StandardLibraryExamplesTest {

    @Test
    void scriptsDrawFromTheGamesDiceAndTheSameSeedGivesTheSameRolls() {
        var engine = OwnDice.diceEngine();
        var first = engine.newVm(_ -> {});
        var second = engine.newVm(_ -> {});
        OwnDice.giveDice(first, 3);
        OwnDice.giveDice(second, 3);
        var source = Source.of("loot.script", "export fn roll() -> i32 { return dice.roll(20); }");
        first.load(source);
        second.load(source);

        var roll = first.function("loot", "roll", IntSupplier.class).getAsInt();

        assertThat(roll).isBetween(1, 20);
        assertThat(second.function("loot", "roll", IntSupplier.class).getAsInt())
                .isEqualTo(roll);
        assertThat(engine.builtInRandom()).isFalse();
        assertThatThrownBy(first::random).isInstanceOf(IllegalStateException.class);
    }
}
