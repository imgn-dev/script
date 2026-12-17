package be.imgn.script.docs.examples.saving;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.Engine;
import be.imgn.script.InvalidSaveException;
import be.imgn.script.Migration;
import be.imgn.script.SavedVm;
import be.imgn.script.Source;
import be.imgn.script.StateMismatchException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class SavingExamplesTest {

    private final List<String> console = new ArrayList<>();
    private final Campaign campaign = new Campaign(console::add);

    private byte[] savedOnTheMarch() {
        var vm = campaign.newGame();
        vm.call("camp", "recruit", "Oksana");
        vm.call("camp", "recruit", "Dmytro");
        vm.call("camp", "setOut");
        vm.advance(4.0f);
        return vm.save();
    }

    @Test
    void aRestoredGameGoesOnWhereTheSavedOneStopped() {
        var save = savedOnTheMarch();
        console.clear();

        var vm = campaign.loadGame(save, Campaign.script("camp.script"), Migration.DEFAULT);
        vm.advance(6.0f);

        assertThat(console).containsExactly("Day 2: the column reaches the ford");
        assertThat(vm.evaluateInModule("camp", "captain")).isSameAs(Captain.named("Oksana"));
        assertThat(vm.save()).isNotEqualTo(save);
        assertThat(SavedVm.parse(save).moduleNames()).containsExactly("camp");
    }

    @Test
    void theSameStateSavesToTheSameBytes() {
        assertThat(savedOnTheMarch()).isEqualTo(savedOnTheMarch());
    }

    @Test
    void theNewVersionNeedsTheMigration() {
        var save = savedOnTheMarch();

        assertThatThrownBy(() -> campaign.loadGame(save, Campaign.script("camp-v2.script"), Migration.DEFAULT))
                .isInstanceOfSatisfying(
                        StateMismatchException.class,
                        e -> assertThat(e.unresolved()).hasSize(2))
                .hasMessage("""
                        the save does not match the current code (2 unresolved):
                          - coroutine 'camp.march' was edited
                          - module 'camp': variable 'bag' of type 'List<string>' is not in the current code""");
    }

    @Test
    void theMigrationRenamesTheBagAndRestartsTheMarch() {
        var save = savedOnTheMarch();
        console.clear();

        var vm = campaign.loadGame(save, Campaign.script("camp-v2.script"), Campaign.CAMP_V2);
        vm.call("camp", "report");
        vm.advance(1.0f);
        vm.advance(10.0f);

        assertThat(console)
                .containsExactly(
                        "migrated: coroutine 'camp.march' was edited",
                        "migrated: module 'camp': variable 'bag' of type 'List<string>' is not in the current code",
                        "recruits: 2, leader: Oksana, morale: 5, items: 1",
                        "Day 1: the column marches in the rain",
                        "Day 2: the column reaches the ford");
    }

    @Test
    void aDamagedSaveIsRejectedWhenItIsParsed() {
        var save = savedOnTheMarch();
        var damaged = Arrays.copyOf(save, save.length);
        damaged[damaged.length / 2] ^= 0x40;

        assertThatThrownBy(() -> SavedVm.parse(damaged))
                .isInstanceOf(InvalidSaveException.class)
                .hasMessageEndingWith(": the checksum does not match; the file is damaged");
        assertThat(SavedVm.parse(save).formatVersion()).isEqualTo(3);
    }

    @Test
    void aJavaObjectWithoutACodecCannotBeSaved() {
        var vm = Engine.builder().declareClass(Captain.class).build().newVm(_ -> {});
        vm.load(Source.of("camp.script", "var captain = Captain.named(\"Oksana\");"));

        assertThatThrownBy(vm::save)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("cannot save: no codec for be.imgn.script.docs.examples.saving.Captain at 'camp.captain'");
    }
}
