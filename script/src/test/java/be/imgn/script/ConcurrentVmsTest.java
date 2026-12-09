package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.IntBinaryOperator;
import java.util.function.IntSupplier;
import org.junit.jupiter.api.Test;

/// Several VMs of one engine, each confined to its own thread, running at once (milestone 2 design 1.4): the engine's
/// definitions and its snippet cache are the state they share.
class ConcurrentVmsTest {

    private static final int THREADS = 8;
    private static final int ROUNDS = 100;
    private static final int BONUS = 5;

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
}
