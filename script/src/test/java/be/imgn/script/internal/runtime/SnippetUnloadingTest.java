package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import be.imgn.script.Vm;
import be.imgn.script.internal.ApiAccess;
import java.lang.ref.WeakReference;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import org.junit.jupiter.api.Test;

/// A snippet's unit is collectable once neither the VM's cache nor a handle targets it (milestone 2 design 6.6). The
/// waits for the collector are bounded, and the assertions do not depend on when exactly it runs.
class SnippetUnloadingTest {

    private static final Duration MAXIMUM_WAIT = Duration.ofSeconds(5);
    private static final int SMALL_CAPACITY = 4;
    private static final int DISTINCT_SNIPPETS = 2_000;

    @Test
    void anEvictedSnippetsLoaderIsCollected() throws InterruptedException {
        var vm = Engine.builder().snippetCacheCapacity(1).build().newVm(_ -> {});
        var snippets = snippetsOf(vm);
        vm.evaluate("1 + 1");
        var evicted = new WeakReference<>(snippets.cachedLoaders().getFirst());

        vm.evaluate("2 + 2");

        assertThat(collectUntil(() -> evicted.get() == null))
                .as("the evicted snippet's class loader should be collected: nothing but the VM cache held it")
                .isTrue();
        // The VM, and so its cache, is still alive: eviction, not the VM's collection, freed the loaders.
        assertThat(snippets.cachedKeys()).isNotEmpty();
    }

    @Test
    void aSnippetsLoaderIsCollectedOnceItsHandleRelinkedAwayFromIt() throws InterruptedException {
        var vm = Engine.create().newVm(_ -> {});
        vm.defineConstant("bonus", ScriptType.I32, 1);
        var withBonus = vm.snippet("bonus + 1", IntSupplier.class);
        assertThat(withBonus.getAsInt()).isEqualTo(2);
        var original = new WeakReference<>(snippetsOf(vm).cachedLoaders().getFirst());

        vm.defineConstant("bonus", ScriptType.I32, 5);
        assertThat(withBonus.getAsInt()).isEqualTo(6);

        assertThat(collectUntil(() -> original.get() == null))
                .as("the replaced snippet's class loader should be collected: the handle and the cache moved on")
                .isTrue();
        assertThat(withBonus.getAsInt()).isEqualTo(6);
    }

    @Test
    void thousandsOfDistinctEvaluationsKeepABoundedNumberOfLoadersAlive() throws InterruptedException {
        var vm = Engine.builder().snippetCacheCapacity(SMALL_CAPACITY).build().newVm(_ -> {});
        var snippets = snippetsOf(vm);
        var loaders = new ArrayList<WeakReference<ScriptClassLoader>>();
        for (var index = 0; index < DISTINCT_SNIPPETS; index++) {
            assertThat(vm.evaluate(index + " + 1")).isEqualTo(index + 1);
            loaders.add(new WeakReference<>(snippets.cachedLoaders().getLast()));
        }

        assertThat(collectUntil(() -> liveCount(loaders) <= SMALL_CAPACITY))
                .as(
                        "at most the cached snippets' loaders should stay alive, but %d of %d are",
                        liveCount(loaders), DISTINCT_SNIPPETS)
                .isTrue();
        // The VM, and so its cache, is still alive: eviction, not the VM's collection, freed the loaders.
        assertThat(snippets.cachedKeys()).isNotEmpty();
    }

    private static long liveCount(List<WeakReference<ScriptClassLoader>> loaders) {
        return loaders.stream().filter(loader -> loader.get() != null).count();
    }

    /// Runs the collector until `condition` holds, for at most [#MAXIMUM_WAIT]; returns whether it holds.
    static boolean collectUntil(BooleanSupplier condition) throws InterruptedException {
        var deadline = System.nanoTime() + MAXIMUM_WAIT.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                return false;
            }
            System.gc();
            Thread.sleep(10);
        }
        return true;
    }

    private static VmSnippets snippetsOf(Vm vm) {
        return ApiAccess.factory().runtimeOf(vm).snippets();
    }
}
