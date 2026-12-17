package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/// Saves of the state of chosen modules (`vm.save(Set)`): what is saved, what is left out, what is saved as code,
/// what refuses the save, and how the save restores.
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class SubsetSaveTest {

    private static final String TOOLS = """
            export var opened = 0;
            export fn describe(n: i32) -> string { return "tool ${n}"; }
            on tick(dt) { print("tools tick"); }
            let watcher = events.tick.subscribe(fn(dt) => print("tools watch"));
            opened = opened + 1;
            """;

    private static final String GAME = """
            import tools;
            export var gold = 10;
            export var label: fn(i32) -> string = tools.describe;
            let listener = events.tick.subscribe(fn(dt) => print("game watch ${gold}"));
            export fn resume() {}
            """;

    private final Engine engine =
            Engine.builder().declareEvent("tick", ScriptType.F32).build();

    private final List<String> printed = new ArrayList<>();

    private Vm vmWith(String... sources) {
        var vm = engine.newVm(printed::add);
        for (var index = 0; index < sources.length; index += 2) {
            vm.load(Source.of(sources[index] + ".script", sources[index + 1]));
        }
        return vm;
    }

    private List<CompiledModule> compiled(Vm target, String... sources) {
        var list = new ArrayList<Source>();
        for (var index = 0; index < sources.length; index += 2) {
            list.add(Source.of(sources[index] + ".script", sources[index + 1]));
        }
        return engine.compileAll(list, target.definitions());
    }

    @Test
    void theSaveHoldsTheChosenModulesOnly() {
        var vm = vmWith("tools", TOOLS, "game", GAME);
        vm.call("game", "resume");

        var save = SavedVm.parse(vm.save(Set.of("game")));

        assertThat(save.moduleNames()).containsExactly("game");
        assertThat(SavedVm.parse(vm.save(Set.of())).moduleNames()).isEmpty();
        assertThat(SavedVm.parse(vm.save()).moduleNames()).containsExactly("tools", "game");
    }

    @Test
    void aModuleLeftOutRestoresAsANewModule() {
        var vm = vmWith("tools", TOOLS, "game", GAME);
        vm.evaluateInModule("game", "gold = 25;");
        vm.evaluateInModule("tools", "opened = 9;");
        var save = SavedVm.parse(vm.save(Set.of("game")));
        printed.clear();

        var restored = engine.newVm(printed::add);
        var report = restored.restore(save, compiled(restored, "tools", TOOLS, "game", GAME));

        assertThat(report).isEmpty();
        assertThat(restored.evaluateInModule("game", "gold")).isEqualTo(25);
        // The module left out ran its top-level statements again, from its initial state.
        assertThat(restored.evaluateInModule("tools", "opened")).isEqualTo(1);
        assertThat(restored.evaluateInModule("game", "label(3)")).isEqualTo("tool 3");
        printed.clear();
        restored.raise("tick", 1f);
        // The saved subscription comes first, then the new module's handlers, in its order.
        assertThat(printed).containsExactly("game watch 25", "tools tick", "tools watch");
    }

    @Test
    void theSubscriptionsOfAModuleLeftOutAreNotSaved() {
        var vm = vmWith("tools", TOOLS, "game", GAME);

        var save = SavedVm.parse(vm.save(Set.of("game")));
        var restored = engine.newVm(printed::add);
        var quietTools = """
                export var opened = 0;
                export fn describe(n: i32) -> string { return "tool ${n}"; }
                """;
        restored.restore(save, compiled(restored, "tools", quietTools, "game", GAME));

        printed.clear();
        restored.raise("tick", 1f);
        assertThat(printed).containsExactly("game watch 10");
    }

    @Test
    void aRestoredSubsetSavesTheSameBytesOfTheSameModules() {
        var vm = vmWith("tools", TOOLS, "game", GAME);
        var bytes = vm.save(Set.of("game"));

        var restored = engine.newVm(printed::add);
        restored.restore(SavedVm.parse(bytes), compiled(restored, "tools", TOOLS, "game", GAME));

        assertThat(restored.save(Set.of("game"))).isEqualTo(bytes);
    }

    @Test
    void aSubscriptionOfAModuleLeftOutHeldByTheSavedStateRefusesTheSave() {
        var vm = vmWith("tools", """
                export let watcher = events.tick.subscribe(fn(dt) => print("watch"));
                """, "game", """
                import tools;
                let held = [tools.watcher];
                """);

        assertThatThrownBy(() -> vm.save(Set.of("game")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("cannot save: 'game.held[0]' holds a subscription of module 'tools', whose state the save"
                        + " leaves out");
        vm.evaluateInModule("tools", "watcher.cancel();");
        assertThat(SavedVm.parse(vm.save(Set.of("game"))).moduleNames()).containsExactly("game");
    }

    @Test
    void aLiveCoroutineOfAModuleLeftOutHeldByTheSavedStateRefusesTheSave() {
        var vm = vmWith("ai", """
                coroutine fn patrol() {
                    wait next;
                    print("patrol");
                }
                export let guard = start patrol();
                """, "game", """
                import ai;
                let held = ai.guard;
                """);

        assertThatThrownBy(() -> vm.save(Set.of("game")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("cannot save: 'game.held' holds a coroutine started by module 'ai', whose state the save"
                        + " leaves out");
        vm.advance(0.1f);
        assertThat(SavedVm.parse(vm.save(Set.of("game"))).moduleNames()).containsExactly("game");
    }

    @Test
    void aSavedCoroutineWaitingForOneOfAModuleLeftOutRefusesTheSave() {
        var vm = vmWith("ai", """
                export coroutine fn patrol() {
                    wait 10.0;
                }
                export var guard: Option<Coroutine> = None;
                guard = Some(start patrol());
                """, "game", """
                import ai;
                coroutine fn follow() {
                    if let Some(guard) = ai.guard {
                        wait guard;
                    }
                }
                start follow();
                """);

        assertThatThrownBy(() -> vm.save(Set.of("game")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("cannot save: coroutine follow#0 waits for a coroutine started by module 'ai'");
    }

    @Test
    void theLiveCoroutinesOfAModuleLeftOutAreNotSavedAndThoseOfASavedOneAre() {
        var ai = """
                export coroutine fn patrol(name: string) {
                    wait next;
                    print("patrol ${name}");
                }
                start patrol("ai");
                """;
        var game = """
                import ai;
                start ai.patrol("game");
                export fn resume() {}
                """;
        var vm = vmWith("ai", ai, "game", game);
        var save = SavedVm.parse(vm.save(Set.of("game")));

        var restored = engine.newVm(printed::add);
        restored.restore(save, compiled(restored, "ai", ai, "game", game));
        printed.clear();
        restored.advance(0.1f);

        // The saved coroutine, whose function is the module left out's, resumes; that module started its own again.
        assertThat(new HashSet<>(printed)).isEqualTo(Set.of("patrol game", "patrol ai"));
        assertThat(printed).hasSize(2);
    }

    @Test
    void theNamesAreChecked() {
        var vm = vmWith("game", "export var gold = 1;");
        var withNull = new HashSet<String>();
        withNull.add(null);

        assertThatThrownBy(() -> vm.save(nullSet())).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> vm.save(withNull)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> vm.save(Set.of("game", "missing")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("no module named 'missing' is installed");
    }

    /// Returns `null` where the host API takes a non-null set, as a careless host could pass it.
    @SuppressWarnings("NullAway")
    private static Set<String> nullSet() {
        return null;
    }
}
