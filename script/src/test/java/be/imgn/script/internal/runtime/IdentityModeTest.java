package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.Engine;
import be.imgn.script.InvalidSaveException;
import be.imgn.script.Migration;
import be.imgn.script.SaveFixtures;
import be.imgn.script.SavedVm;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.runtime.support.ReferenceCell;
import be.imgn.script.internal.runtime.support.Subscription;
import be.imgn.script.internal.save.IdentityTable;
import be.imgn.script.internal.save.evolution.StateMatcher;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.Test;

/// Milestone 7 plan refinement 9: the round trip of a reload writes Java objects and active subscriptions by
/// identity, which only a decoder given the identity table reads, giving back the very same objects; a save
/// never holds such bytes, and `parse` rejects them.
class IdentityModeTest {

    private static final Engine ENGINE = Engine.builder()
            .declareClass(SaveFixtures.Monster.class)
            .declareEvent("hit", ScriptType.I32)
            .build();

    private final SaveFixtures.Monster monster = new SaveFixtures.Monster(7);
    private final Vm vm = newVm();

    private Vm newVm() {
        var newVm = ENGINE.newVm(_ -> {});
        newVm.defineReadOnlyVariable("host.monster", ScriptType.of(SaveFixtures.Monster.class), monster);
        newVm.load(Source.of("m.script", """
                var held = [host.monster, host.monster];
                var subscription = events.hit.subscribe(fn(n: i32) => print("${n}"));
                """));
        return newVm;
    }

    @Test
    void javaObjectsAndSubscriptionsComeBackAsTheSameObjects() {
        var runtime = ApiAccess.factory().runtimeOf(vm);
        var identities = new IdentityTable();
        var bytes = runtime.roundTrip(identities);
        var modules = new ArrayList<CompilationResult>();
        var installed = new LinkedHashMap<String, InstalledModule>();
        for (var module : runtime.modules()) {
            modules.add(module.compiled());
            installed.put(module.name(), module);
        }
        var subscription = (Subscription) Objects.requireNonNull(((ReferenceCell)
                        Objects.requireNonNull(runtime.module("m")).links().cell("subscription"))
                .get());

        var state = StateMatcher.decodeReload(
                bytes,
                modules,
                runtime.reloadSlots(installed, new ReloadPublications(runtime, List.of(), Map.of())),
                Migration.DEFAULT,
                identities);

        var values = state.modules().getFirst().variables();
        assertThat(values.getFirst().scalars())
                .singleElement()
                .satisfies(list -> assertThat(list).isNotNull());
        assertThat(state.keptSubscriptions()).singleElement().satisfies(kept -> {
            assertThat(kept.subscription()).isSameAs(subscription);
            // The handler is a lambda without captures of a module the reload keeps: its installation constant.
            assertThat(kept.handler()).isSameAs(subscription.value());
        });
        assertThat(Arrays.stream(values.get(1).scalars()).toList()).containsExactly(subscription);
        assertThat(state.registries())
                .singleElement()
                .satisfies(registry -> assertThat(registry.subscriptions()).containsExactly(subscription));
    }

    @Test
    void parseAndADecoderWithoutTheTableRejectIdentityModeBytes() {
        var bytes = ApiAccess.factory().runtimeOf(vm).roundTrip(new IdentityTable());

        assertThatThrownBy(() -> SavedVm.parse(bytes))
                .isInstanceOf(InvalidSaveException.class)
                .hasMessageContaining("invalid save");
        var runtime = ApiAccess.factory().runtimeOf(vm);
        var modules = runtime.modules().stream().map(InstalledModule::compiled).toList();
        assertThatThrownBy(() -> StateMatcher.decode(bytes, modules, runtime.restoreSlots(), Migration.DEFAULT))
                .isInstanceOf(InvalidSaveException.class)
                .hasMessageContaining("invalid save");
    }

    @Test
    void aReloadKeepsTheJavaObjectsTheStateHolds() {
        vm.reload(List.of(Source.of("m.script", """
                var held = [host.monster, host.monster];
                var subscription = events.hit.subscribe(fn(n: i32) => print("${n}"));
                export fn same() -> bool { return held[0] == host.monster && held[1] == host.monster; }
                """)));

        assertThat(vm.call("m", "same")).isEqualTo(true);
        VmInvariants.checkAfterReload(vm);
    }
}
