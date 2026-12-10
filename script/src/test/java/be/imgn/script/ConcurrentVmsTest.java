package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.IntBinaryOperator;
import java.util.function.IntSupplier;
import java.util.function.IntUnaryOperator;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/// Several VMs of one engine, each confined to its own thread, running at once (milestone 2 design 1.4): the engine's
/// definitions and its snippet cache are the state they share. The class is public for its records, which the engine
/// declares.
public class ConcurrentVmsTest {

    private static final int THREADS = 8;
    private static final int ROUNDS = 100;
    private static final int BONUS = 5;
    private static final int STEPS = 1_000;

    /// Creates the test; public, as the class is.
    public ConcurrentVmsTest() {}

    @Test
    void vmsOfOneEngineDefineEvaluateAndCallHandlesConcurrently() throws Exception {
        // A cache smaller than the snippets in use keeps evicting them, so the VMs store into it concurrently as well
        // as find each other's compilations, made against definitions of other types.
        var engine = Engine.builder()
                .snippetCacheCapacity(2)
                .defineConstant("rules.bonus", ScriptType.I32, BONUS)
                .defineFunction("dice.add", IntBinaryOperator.class, Integer::sum)
                .build();

        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(THREADS)) {
            var futures = new ArrayList<Future<Integer>>();
            for (var thread = 0; thread < THREADS; thread++) {
                var base = thread * 1_000;
                futures.add(executor.submit(() -> {
                    start.await();
                    return runRounds(engine, base);
                }));
            }
            start.countDown();

            for (var future : futures) {
                assertThat(future.get(1, TimeUnit.MINUTES)).isEqualTo(ROUNDS);
            }
        }
    }

    /// Records crossing at once on several threads, each with its own VM of one engine (milestone 4 design 8.3): a
    /// host function taking and returning records, called in a loop of the script, a struct argument read by
    /// `vm.function`, and a new record built for the result of `vm.call`.
    @Test
    void vmsOfOneEngineCrossRecordsConcurrently() throws Exception {
        var shift = MethodHandles.lookup()
                .findStatic(
                        ConcurrentVmsTest.class, "shift", MethodType.methodType(Plot.class, Mark.class, Plot.class));
        var engine = Engine.builder()
                .mapRecord(Mark.class, "vec3")
                .declareStruct(Plot.class)
                .defineFunction("survey.shift", shift)
                .build();

        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(THREADS)) {
            var futures = new ArrayList<Future<Integer>>();
            for (var thread = 0; thread < THREADS; thread++) {
                var seed = thread;
                futures.add(executor.submit(() -> {
                    start.await();
                    return crossRecords(engine, seed);
                }));
            }
            start.countDown();

            for (var future : futures) {
                assertThat(future.get(1, TimeUnit.MINUTES)).isEqualTo(ROUNDS);
            }
        }
    }

    /// Crosses records in rounds on one VM on the calling thread, and returns how many rounds completed.
    private static int crossRecords(Engine engine, int seed) {
        var vm = engine.newVm(_ -> {});
        vm.load(Source.of("survey.script", """
                export fn walk(seed: i32) -> i32 {
                    var plot = Plot { label: "walk", at: vec3(f32(seed), 0.0, 0.0), next: None };
                    var step = 0;
                    while step < %d {
                        plot = survey.shift(vec3(1.0, 2.0, 3.0), plot);
                        step += 1;
                    }
                    return i32(plot.at.x);
                }
                export fn make(seed: i32, at: vec3) -> Plot {
                    return Plot { label: "plot ${seed}", at: at * 2.0, next: Some(at) };
                }
                """.formatted(STEPS)));
        var walk = vm.function("survey", "walk", IntUnaryOperator.class);
        var completed = 0;
        for (var round = 0; round < ROUNDS; round++) {
            var at = new Mark(seed, round, 1.0f);
            assertThat(walk.applyAsInt(seed)).isEqualTo(seed + STEPS);
            assertThat(vm.call("survey", "make", seed, at))
                    .isEqualTo(new Plot("plot " + seed, new Mark(2.0f * seed, 2.0f * round, 2.0f), at));
            completed++;
        }
        return completed;
    }

    /// The host function `survey.shift`: moves `plot` along x by the x of `by`, and remembers `by` as its next mark.
    /// Not private, since only a method handle calls it.
    static Plot shift(Mark by, Plot plot) {
        var at = plot.at();
        return new Plot(plot.label(), new Mark(at.x() + by.x(), at.y(), at.z()), by);
    }

    /// Runs the rounds of one VM on the calling thread, and returns how many completed.
    private static int runRounds(Engine engine, int base) {
        var vm = engine.newVm(_ -> {});
        vm.defineVariable("gold", ScriptType.I32, base);
        vm.defineVariable("factor", ScriptType.I32, 0);
        // The handle reads `factor`, which every round redefines with another type, so each call after a round's
        // redefinition compiles it again or takes it from the engine's cache.
        var goldWithBonus = vm.snippet("let seen = factor; dice.add(gold, rules.bonus)", IntSupplier.class);
        var completed = 0;
        for (var round = 0; round < ROUNDS; round++) {
            var gold = base + round;
            vm.defineVariable("gold", ScriptType.I32, gold);
            if (round % 2 == 0) {
                vm.defineVariable("factor", ScriptType.I32, round);
                assertThat(vm.evaluate("factor + factor")).isEqualTo(2 * round);
            } else {
                vm.defineVariable("factor", ScriptType.F32, round + 0.5f);
                assertThat(vm.evaluate("factor + factor")).isEqualTo(2 * round + 1.0f);
            }
            assertThat(goldWithBonus.getAsInt()).isEqualTo(gold + BONUS);
            assertThat(vm.evaluate("gold += rules.bonus; gold")).isEqualTo(gold + BONUS);
            assertThat(goldWithBonus.getAsInt()).isEqualTo(gold + 2 * BONUS);
            completed++;
        }
        return completed;
    }

    /// A record mapped to `vec3`.
    @NullMarked
    public record Mark(float x, float y, float z) {}

    /// A record declared as the struct `Plot`: a text, a nested record and a nullable one.
    @NullMarked
    public record Plot(String label, Mark at, @Nullable Mark next) {}
}
