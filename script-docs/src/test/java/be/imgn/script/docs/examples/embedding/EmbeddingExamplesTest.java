package be.imgn.script.docs.examples.embedding;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.Engine;
import be.imgn.script.ScriptTrap;
import be.imgn.script.Source;
import be.imgn.script.TrapKind;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EmbeddingExamplesTest {

    @Test
    void theShopSellsWhatThePartyCanAfford() {
        var host = new ShopHost();
        host.load();

        assertThat(host.buy("rope")).isTrue();
        assertThat(host.buy("lantern")).isFalse();
        assertThat(host.gold()).isEqualTo(22);
        assertThat(host.console()).containsExactly("rope sold for 8 gold, 22 left");
    }

    @Test
    void theCartComesBackAfterTwoSecondsOfFrames() {
        var host = new ShopHost();
        host.load();
        host.setHour(9);

        host.sendCart();
        host.frame(1.0f);
        assertThat(host.console()).containsExactly("The cart leaves at 9:00");
        host.frame(1.0f);

        assertThat(host.console()).containsExactly("The cart leaves at 9:00", "The cart is back with 6 lanterns");
        assertThat(host.traps()).isEmpty();
    }

    @Test
    void aFixedStepHostResumesAWaitOfHalfASecondAtTheThirtiethTick() {
        var host = new FixedStepHost();
        host.load("""
                coroutine fn blink() {
                    wait 0.5;
                    print("blink");
                }
                start blink();
                """);

        for (var frame = 0; frame < 29; frame++) {
            host.frame();
        }
        assertThat(host.console()).isEmpty();
        host.frame();

        assertThat(host.console()).containsExactly("blink");
        assertThat(host.ticks()).isEqualTo(30);
        assertThat(host.traps()).isEmpty();
    }

    @Test
    void aModuleCompiledOnAnotherThreadInstallsOnTheVmsThread() throws Exception {
        var host = new ShopHost();
        host.load();
        var source = Source.of("bank.script", "export fn deposit(amount: i32) { party.gold -= amount; }");

        try (var executor = Executors.newSingleThreadExecutor()) {
            var module = host.compileInBackground(source, executor);

            assertThat(module.moduleName()).isEqualTo("bank");
        }
        host.vm().call("bank", "deposit", 10);
        assertThat(host.gold()).isEqualTo(20);
    }

    @Test
    void aFolderLoadsWithEachScriptNamedAfterItsPath(@TempDir Path scripts) throws IOException {
        Files.createDirectories(scripts.resolve("shop"));
        Files.writeString(scripts.resolve("prices.script"), "export fn priceOf(item: string) -> i32 { return 8; }");
        Files.writeString(scripts.resolve("shop/stall.script"), """
                import prices;
                export fn buy(item: string) -> i32 {
                    party.gold -= prices.priceOf(item);
                    return party.gold;
                }
                """);
        Files.writeString(scripts.resolve("shop/notes.txt"), "not a script");
        var host = new ShopHost();

        host.loadFolder(scripts);

        assertThat(host.vm().call("shop.stall", "buy", "rope")).isEqualTo(22);
    }

    @Test
    void definitionsOfAnotherEnginesVmAreRefused() {
        var host = new ShopHost();
        var other = Engine.create().newVm(_ -> {});

        assertThatThrownBy(() -> ShopHost.engine().compile(Source.of("a.script", ""), other.definitions()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("the definitions were taken from a VM of another engine");
        assertThat(host.vm()).isNotNull();
    }

    @Test
    void theHostCallsOnlyExportedFunctionsThatAreNotCoroutines() {
        var host = new ShopHost();
        host.load();

        assertThatThrownBy(() -> host.vm().call("shop", "cart"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cart");
        assertThatThrownBy(() -> host.vm().call("shop", "buy", 3)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aModuleWhoseTopLevelTrapsIsNotInstalledButThoseBeforeItAre() {
        var host = new ShopHost();
        var vm = host.vm();

        assertThatThrownBy(() -> vm.loadAll(List.of(
                        Source.of("first.script", "export fn one() -> i32 { return 1; }"),
                        Source.of("second.script", "let zero = 0;\nprint(1 / zero);"))))
                .isInstanceOfSatisfying(ScriptTrap.class, trap -> {
                    assertThat(trap.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
                    assertThat(trap.moduleName()).isEqualTo("second");
                });
        assertThat(vm.call("first", "one")).isEqualTo(1);
        vm.load(Source.of("second.script", "export fn two() -> i32 { return 2; }"));
        assertThat(vm.call("second", "two")).isEqualTo(2);
    }
}
