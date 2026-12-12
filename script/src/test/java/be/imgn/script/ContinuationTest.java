package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.internal.runtime.VmInvariants;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

/// A restored VM continues exactly as the VM it was saved from would have (milestone 7 design 16.2): a module
/// with an entity update loop, quests whose subscriptions cancel themselves, a dialogue state, collections
/// changed in place and random draws runs [#STEPS] steps uninterrupted, and again with a save and a restore
/// into a new VM after step `k`, for every `k`; then a seeded generator of operation sequences runs each
/// sequence uninterrupted and with saves chained at seeded points. Both runs print the same lines, reach the
/// same counted objects with the same holders, and save the same bytes at the end.
class ContinuationTest {

    private static final int STEPS = 50;

    private static final int SEEDS = 20;

    private static final int OPERATIONS = 200;

    private static final Engine ENGINE =
            Engine.builder().declareEvent("progress", ScriptType.I32).build();

    private static final Source WORLD = Source.of("world", """
            enum Dialogue { Idle, Talking(i32), Done { lines: i32 } }
            struct Entity { name: string, x: i32, hp: i32, }
            var entities = [Entity { name: "a", x: 0, hp: 5 }, Entity { name: "b", x: 3, hp: 7 }];
            var dialogue = Dialogue.Idle;
            var visits: Map<string, i32> = [:];
            var quests: Map<i32, Subscription> = [:];
            var progress = 0;
            var draws: List<i32> = [];
            var nextQuest = 0;

            export fn startQuest(goal: i32) {
                let id = nextQuest;
                nextQuest += 1;
                quests[id] = events.progress.subscribe(fn(n: i32) {
                    progress += n;
                    if progress >= goal {
                        print("quest ${id} done at ${progress}");
                        if let Some(handle) = quests.remove(id) {
                            handle.cancel();
                        }
                    }
                });
            }

            export fn update(step: i32) {
                for var entity in entities {
                    entity.x += entity.hp % 3 + 1;
                    entity.hp -= 1;
                }
                entities.removeWhere(fn(e) => e.hp <= 0);
                if step % 4 == 0 {
                    entities.add(Entity { name: "n${step}", x: step, hp: step % 6 + 2 });
                }
                visits["e${entities.length}"] = match visits.get("e${entities.length}") { Some(n) => n + 1, None => 1 };
            }

            export fn talk(step: i32) {
                dialogue = match dialogue {
                    Dialogue.Idle => Dialogue.Talking(1),
                    Dialogue.Talking(n) =>
                        if n >= step % 5 + 1 { Dialogue.Done { lines: n } } else { Dialogue.Talking(n + 1) },
                    Dialogue.Done { lines } => { print("dialogue of ${lines} lines"); Dialogue.Idle },
                };
            }

            export fn draw() {
                draws.add(random.range(0, 1000));
                if draws.length > 6 {
                    draws.removeAt(0);
                }
                draws.sort();
            }

            export fn report() {
                var text = "";
                for entity in entities {
                    text = text + "${entity.name}@${entity.x}/${entity.hp} ";
                }
                print("${text}| ${draws} | ${quests.length} ${progress} | ${visits.length}");
            }

            export fn step(step: i32) {
                if step % 7 == 0 {
                    startQuest(step % 11 + 3);
                }
                update(step);
                talk(step);
                draw();
                events.progress.raise(step % 3 + 1);
                if step % 5 == 0 {
                    report();
                }
            }
            """);

    /// The module, compiled once: every VM of the test installs or restores it.
    private static final CompiledModule COMPILED =
            ENGINE.compile(WORLD, ENGINE.newVm(_ -> {}).definitions());

    /// Runs the steps with a save and restore after step `k`, for every `k`: the uninterrupted run saves after
    /// each step, and each save is restored into a new VM that runs the steps left.
    @Test
    void aRestoreAfterAnyStepContinuesAsTheUninterruptedRun() {
        var uninterrupted = Run.start();
        var saves = new ArrayList<byte[]>();
        var printed = new ArrayList<Integer>();
        for (var step = 0; step < STEPS; step++) {
            saves.add(uninterrupted.vm.save());
            printed.add(uninterrupted.output.size());
            uninterrupted.vm.call("world", "step", step);
        }
        assertThat(uninterrupted.output)
                .anyMatch(line -> line.startsWith("quest "))
                .anyMatch(line -> line.startsWith("dialogue "));

        for (var k = 1; k < STEPS; k++) {
            var run = Run.restoredFrom(saves.get(k), uninterrupted.output.subList(0, printed.get(k)));
            for (var step = k; step < STEPS; step++) {
                run.vm.call("world", "step", step);
            }
            run.assertSameAs(uninterrupted, "a restore after step " + k);
        }
    }

    /// Runs seeded sequences of the module's operations with saves chained at seeded points.
    @Test
    void seededOperationsContinueAcrossChainedSaves() {
        for (var seed = 0; seed < SEEDS; seed++) {
            var uninterrupted = Run.start();
            var interrupted = Run.start();
            var random = new SplittableRandom(seed);
            for (var operation = 0; operation < OPERATIONS; operation++) {
                var choice = random.nextInt(6);
                var argument = random.nextInt(20);
                if (random.nextInt(20) == 0) {
                    interrupted.saveAndRestore();
                }
                uninterrupted.perform(choice, argument);
                interrupted.perform(choice, argument);
            }
            interrupted.assertSameAs(uninterrupted, "seed " + seed);
        }
    }

    /// A VM running the module, compiled once for every VM, which a save and restore replaces with a new VM
    /// restored from its save, printing into the same list.
    private static final class Run {

        private final List<String> output;
        private Vm vm;

        private Run(List<String> output) {
            this.output = output;
            vm = ENGINE.newVm(this.output::add);
        }

        static Run start() {
            var run = new Run(new ArrayList<>());
            run.vm.random().seed(11);
            run.vm.install(COMPILED);
            return run;
        }

        /// Returns a run restored from `bytes`, which printed `printed` before it.
        static Run restoredFrom(byte[] bytes, List<String> printed) {
            var run = new Run(new ArrayList<>(printed));
            run.restore(bytes);
            return run;
        }

        void saveAndRestore() {
            var bytes = vm.save();
            vm = ENGINE.newVm(output::add);
            restore(bytes);
        }

        private void restore(byte[] bytes) {
            assertThat(vm.restore(SavedVm.parse(bytes), List.of(COMPILED))).isEmpty();
            VmInvariants.check(vm);
            assertThat(vm.save()).isEqualTo(bytes);
        }

        void perform(int choice, int argument) {
            switch (choice) {
                case 0 -> vm.call("world", "startQuest", argument % 9 + 2);
                case 1 -> vm.call("world", "update", argument);
                case 2 -> vm.call("world", "talk", argument);
                case 3 -> vm.call("world", "draw");
                case 4 -> vm.call("world", "report");
                default -> vm.call("world", "step", argument);
            }
        }

        void assertSameAs(Run expected, String description) {
            VmInvariants.check(vm);
            assertThat(output).as(description).isEqualTo(expected.output);
            assertThat(VmInvariants.counts(vm)).as(description).isEqualTo(VmInvariants.counts(expected.vm));
            assertThat(vm.save()).as(description).isEqualTo(expected.vm.save());
        }
    }
}
