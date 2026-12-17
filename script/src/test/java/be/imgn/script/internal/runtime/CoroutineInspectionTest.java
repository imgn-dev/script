package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Engine;
import be.imgn.script.Inspection;
import be.imgn.script.Source;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.runtime.support.CaptureLayout;
import be.imgn.script.internal.runtime.support.CoroutineStarter;
import be.imgn.script.internal.runtime.support.ModuleIndex;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/// Inspection of a live coroutine whose starting module is not an installed module (milestone 10 design 8): it
/// reports the starter as absent, rather than naming the module of the coroutine's function.
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class CoroutineInspectionTest {

    @Test
    void aCoroutineOfNoInstalledStartingModuleHasNoModule() {
        var vm = Engine.builder().build().newVm(_ -> {});
        vm.load(Source.of("quests.script", "export coroutine fn walk() {\n    wait 5.0;\n}"));
        var runtime = ApiAccess.factory().runtimeOf(vm);
        var quests = Objects.requireNonNull(runtime.installedModuleOrNull("quests"));
        var slot = quests.links().coroutineSlot(FunctionIdentity.coroutine("quests", "walk"), CaptureLayout.none());
        var starter = new CoroutineStarter(runtime.scheduler(), ModuleIndex.NONE, false);

        starter.start(starter.create(slot, 0, 0, 0, 0));

        var coroutines = vm.inspect().coroutines();
        assertThat(coroutines)
                .containsExactly(new Inspection.Coroutine("quests.walk", null, "waiting 5.0 s", "quests.script:2"));
        assertThat(coroutines.getFirst().module()).isEmpty();
        assertThat(coroutines.getFirst()).hasToString("quests.walk: waiting 5.0 s at quests.script:2");
        VmInvariants.check(vm);
    }
}
