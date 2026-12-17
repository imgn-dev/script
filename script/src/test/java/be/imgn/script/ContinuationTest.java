package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.internal.runtime.VmInvariants;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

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

    private static final int TICKS = 100;

    private static final float TICK_SECONDS = 0.1f;

    /// The ticks before which a metered run is saved and restored.
    private static final List<Integer> METERED_RESTORES = List.of(1, 5, 7, 12, 30, 41, 66, 99);

    /// Coroutines of every wait kind, ticked by the host: owners and their children, timers and the watchers of
    /// one, a map loop after removals, a condition, many waiters of one coroutine some of which are cancelled, a
    /// waiter of a coroutine that is cancelled, and the review's nested-start program (milestone 10 reviews,
    /// targeted round B3): `c` and `a` wait on `h`, and `a` starts `b`, which waits on `h` too: `b` joins the list
    /// while `a` runs its start, before `a` does, so it is resumed between `c` and `a`, before and after a load.
    private static final Source SCENES = Source.of("scenes", """
            var flag = false;
            var doomed: List<Coroutine> = [];
            var watchers: List<Coroutine> = [];
            var scores: Map<string, i32> = ["a": 1, "b": 2, "c": 3, "d": 4, "e": 5];

            coroutine fn child(n: i32) -> i32 {
                var i = 0;
                while i < n {
                    i += 1;
                    wait next;
                }
                return n * 10;
            }

            coroutine fn owner(n: i32) {
                let r = wait child(n);
                print("owner ${n} got ${r}");
            }

            coroutine fn timer(name: string, seconds: f32) {
                var count = 0;
                while count < 3 {
                    wait seconds;
                    count += 1;
                    print("${name} ${count}");
                }
            }

            coroutine fn watcher(name: string, c: Coroutine) {
                wait c;
                print("${name} saw it end");
            }

            coroutine fn mapper() {
                for k, v in scores {
                    print("map ${k} ${v}");
                    wait next;
                }
            }

            coroutine fn flagged() {
                wait until flag;
                print("flag seen");
            }

            coroutine fn h() {
                wait next;
                wait next;
                print("h done");
            }

            coroutine fn b(x: Coroutine) {
                wait x;
                print("b");
            }

            coroutine fn a(x: Coroutine) {
                start b(x);
                wait x;
                print("a");
            }

            coroutine fn c(x: Coroutine) {
                wait x;
                print("c");
            }

            export fn begin() {
                let hh = start h();
                start c(hh);
                start a(hh);
                start owner(3);
                start owner(5);
                let t = start timer("t", 0.35);
                start watcher("w", t);
                start timer("u", 0.8);
                start mapper();
                start flagged();
                let gone = start child(50);
                start watcher("x", gone);
                doomed.add(gone);
                let long = start child(40);
                for i in 0..6 {
                    watchers.add(start watcher("v${i}", long));
                }
            }

            export fn step(tick: i32) {
                if tick == 3 {
                    scores.remove("b");
                }
                if tick == 5 {
                    watchers[1].cancel();
                    watchers[3].cancel();
                }
                if tick == 6 {
                    doomed[0].cancel();
                }
                if tick == 9 {
                    flag = true;
                }
                if tick % 13 == 0 {
                    start owner(tick % 4 + 1);
                }
            }
            """);

    private static final Engine SCENES_ENGINE = Metering.UNMETERED.builder().build();

    private static final Engine METERED_SCENES_ENGINE =
            Metering.METERED.builder().build();

    private static final CompiledModule SCENES_COMPILED =
            SCENES_ENGINE.compile(SCENES, SCENES_ENGINE.newVm(_ -> {}).definitions());

    private static final CompiledModule METERED_SCENES_COMPILED = METERED_SCENES_ENGINE.compile(
            SCENES, METERED_SCENES_ENGINE.newVm(_ -> {}).definitions());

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

    /// Runs the coroutines' ticks with a save and restore before tick `k`, for every `k`, unmetered: the restored
    /// VM prints what the uninterrupted one prints, with joins, owned joins, deadlines, a map loop after removals,
    /// waiters cancelled with the coroutine they wait for, and the review's nested start, all in the same order.
    @Test
    @Timeout(60)
    void aRestoreBeforeAnyTickContinuesTheCoroutinesAsTheUninterruptedRun() {
        var uninterrupted = Scenes.start(Metering.UNMETERED, ResourceLimits.NONE);
        var saves = new ArrayList<byte[]>();
        var printed = new ArrayList<Integer>();
        for (var tick = 0; tick < TICKS; tick++) {
            saves.add(uninterrupted.vm.save());
            printed.add(uninterrupted.output.size());
            uninterrupted.tick(tick);
        }
        assertThat(uninterrupted.output)
                .containsSubsequence("h done", "c", "b", "a")
                .contains("owner 3 got 30", "t 3", "map e 5", "flag seen", "v0 saw it end")
                .doesNotContain("x saw it end", "v1 saw it end", "v3 saw it end");

        for (var k = 1; k < TICKS; k++) {
            var run = Scenes.restoredFrom(
                    Metering.UNMETERED,
                    ResourceLimits.NONE,
                    saves.get(k),
                    uninterrupted.output.subList(0, printed.get(k)));
            for (var tick = k; tick < TICKS; tick++) {
                run.tick(tick);
            }
            run.assertSameAs(uninterrupted, "a restore before tick " + k);
        }
    }

    /// The same, metered under execution budgets tight enough that ticks run out of their share: a coroutine held
    /// or a trap at another tick would show that the restored VM charges other steps than the uninterrupted one,
    /// waiters cancelled before the save included (design 3.3: the save drops them, uncharged).
    @Test
    @Timeout(120)
    void aMeteredRestoreChargesWhatTheUninterruptedRunCharges() {
        var outcomes = new HashSet<List<String>>();
        for (var budget = 10L; budget <= 400L; budget += 13L) {
            var limits = ResourceLimits.DEFAULT.withExecutionBudget(budget);
            var uninterrupted = Scenes.start(Metering.METERED, limits);
            var saves = new ArrayList<byte[]>();
            var printed = new ArrayList<Integer>();
            for (var tick = 0; tick < TICKS; tick++) {
                saves.add(uninterrupted.vm.save());
                printed.add(uninterrupted.output.size());
                uninterrupted.tick(tick);
            }
            outcomes.add(uninterrupted.output);
            for (var k : METERED_RESTORES) {
                var run = Scenes.restoredFrom(
                        Metering.METERED, limits, saves.get(k), uninterrupted.output.subList(0, printed.get(k)));
                for (var tick = k; tick < TICKS; tick++) {
                    run.tick(tick);
                }
                run.assertSameAs(uninterrupted, "budget " + budget + ", a restore before tick " + k);
            }
        }
        assertThat(outcomes).as("runs that the budgets change").hasSizeGreaterThan(2);
    }

    /// The same, metered under a maximum VM size tight enough that ticks and steps trap on it: coroutines that
    /// ended before the save, which a restore rebuilds without their arrays (plan amendment 40), must not make the
    /// restored VM's size, and so its traps, differ from the uninterrupted one's.
    @Test
    @Timeout(120)
    void aRestoreUnderATightVmSizeChargesWhatTheUninterruptedRunCharges() {
        var unlimited = Scenes.start(Metering.METERED, ResourceLimits.DEFAULT);
        var smallest = Long.MAX_VALUE;
        var largest = 0L;
        for (var tick = 0; tick < TICKS; tick++) {
            unlimited.tick(tick);
            smallest = Math.min(smallest, unlimited.vm.size());
            largest = Math.max(largest, unlimited.vm.size());
        }
        var outcomes = new HashSet<List<String>>();
        var step = Math.max(1, (largest - smallest) / 8);
        for (var maxSize = smallest - step; maxSize <= largest; maxSize += step) {
            var limits = ResourceLimits.DEFAULT.withMaxVmSize(maxSize);
            var uninterrupted = Scenes.start(Metering.METERED, limits);
            var saves = new ArrayList<byte[]>();
            var printed = new ArrayList<Integer>();
            for (var tick = 0; tick < TICKS; tick++) {
                saves.add(uninterrupted.vm.save());
                printed.add(uninterrupted.output.size());
                uninterrupted.tick(tick);
            }
            outcomes.add(uninterrupted.output);
            for (var k : METERED_RESTORES) {
                var run = Scenes.restoredFrom(
                        Metering.METERED, limits, saves.get(k), uninterrupted.output.subList(0, printed.get(k)));
                for (var tick = k; tick < TICKS; tick++) {
                    run.tick(tick);
                }
                run.assertSameAs(uninterrupted, "max VM size " + maxSize + ", a restore before tick " + k);
            }
        }
        assertThat(outcomes).as("runs that the maximum sizes change").hasSizeGreaterThan(2);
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

    /// A VM running [#SCENES] in a metering mode, ticked by the host, which a restore replaces with a new VM.
    private static final class Scenes {

        private final Metering metering;
        private final ResourceLimits limits;
        private final List<String> output;
        private final Engine engine;
        private final CompiledModule compiled;
        private final Vm vm;

        private Scenes(Metering metering, ResourceLimits limits, List<String> output) {
            this.metering = metering;
            this.limits = limits;
            this.output = output;
            engine = metering == Metering.UNMETERED ? SCENES_ENGINE : METERED_SCENES_ENGINE;
            compiled = metering == Metering.UNMETERED ? SCENES_COMPILED : METERED_SCENES_COMPILED;
            vm = engine.newVm(this.output::add);
        }

        static Scenes start(Metering metering, ResourceLimits limits) {
            var scenes = new Scenes(metering, limits, new ArrayList<>());
            scenes.vm.install(scenes.compiled);
            scenes.vm.call("scenes", "begin");
            scenes.vm.setLimits(limits);
            return scenes;
        }

        /// Returns a run restored from `bytes`, which printed `printed` before it.
        static Scenes restoredFrom(Metering metering, ResourceLimits limits, byte[] bytes, List<String> printed) {
            var scenes = new Scenes(metering, limits, new ArrayList<>(printed));
            scenes.vm.setLimits(limits);
            assertThat(scenes.vm.restore(SavedVm.parse(bytes), List.of(scenes.compiled)))
                    .isEmpty();
            VmInvariants.check(scenes.vm);
            assertThat(scenes.vm.save()).isEqualTo(bytes);
            return scenes;
        }

        /// Runs the host's step of `tick`, then the tick, either of which may run out of budget: a tick runs every
        /// coroutine, then throws the first trap with the later ones suppressed, which the output records.
        void tick(int tick) {
            try {
                vm.call("scenes", "step", tick);
            } catch (ScriptTrap trap) {
                output.add("step " + tick + ": " + trap.getMessage());
            }
            try {
                vm.advance(TICK_SECONDS);
            } catch (ScriptTrap trap) {
                output.add("tick " + tick + ": " + trap.getMessage() + " and " + trap.getSuppressed().length + " more");
            }
        }

        void assertSameAs(Scenes expected, String description) {
            VmInvariants.check(vm);
            assertThat(output).as(description).isEqualTo(expected.output);
            assertThat(vm.size()).as(description).isEqualTo(expected.vm.size());
            assertThat(VmInvariants.counts(vm)).as(description).isEqualTo(VmInvariants.counts(expected.vm));
            assertThat(vm.save()).as(description).isEqualTo(expected.vm.save());
        }

        @Override
        public String toString() {
            return metering + " " + limits;
        }
    }
}
