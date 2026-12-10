package be.imgn.script.internal.runtime;

import static be.imgn.script.internal.runtime.ColumnStorageTest.INTEGERS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.RuntimeHooks;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/// The runtime's test hooks act on the thread that installed them only (milestone 5 plan refinement 5), so that test
/// classes running concurrently never see each other's.
class RuntimeHooksTest {

    private static final int THREADS = 3;

    private static final long TIMEOUT_SECONDS = 30;

    @Test
    void eachThreadSeesOnlyItsOwnHook() throws InterruptedException, ExecutionException, TimeoutException {
        var seenByFirst = new CopyOnWriteArrayList<String>();
        var seenBySecond = new CopyOnWriteArrayList<String>();
        // All three threads have installed their hooks, or decided to have none, before any of them reaches a point.
        var installed = new CyclicBarrier(THREADS);
        try (var executor = Executors.newFixedThreadPool(THREADS)) {
            var first = executor.submit(() -> retainAndRelease(point -> seenByFirst.add("first " + point), installed));
            var second =
                    executor.submit(() -> retainAndRelease(point -> seenBySecond.add("second " + point), installed));
            var none = executor.submit(() -> retainAndRelease(null, installed));
            first.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            second.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            none.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        }

        assertThat(seenByFirst).containsExactly("first allocation", "first retain", "first release");
        assertThat(seenBySecond).containsExactly("second allocation", "second retain", "second release");
    }

    @Test
    void aThreadCannotInstallTwoHooks() {
        RuntimeHooks.install(_ -> {});
        try {
            assertThatThrownBy(() -> RuntimeHooks.install(_ -> {})).isInstanceOf(IllegalStateException.class);
        } finally {
            RuntimeHooks.remove();
        }
    }

    @Test
    void aRemovedHookSeesNothingMore() {
        var seen = new CopyOnWriteArrayList<String>();
        RuntimeHooks.install(seen::add);
        RuntimeHooks.remove();

        ColumnStorage.retain(ColumnStorage.create(INTEGERS, 0));

        assertThat(seen).isEmpty();
    }

    /// Installs `hook` on the current thread unless it is `null`, waits for the other threads, then creates, retains
    /// and releases a storage, whose holders it returns; removes the hook.
    private static int retainAndRelease(RuntimeHooks.@Nullable Hook hook, CyclicBarrier installed)
            throws InterruptedException, BrokenBarrierException, TimeoutException {
        if (hook != null) {
            RuntimeHooks.install(hook);
        }
        try {
            installed.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            var storage = ColumnStorage.create(INTEGERS, 0);
            ColumnStorage.retain(storage);
            ColumnStorage.release(storage);
            return storage.holders();
        } finally {
            RuntimeHooks.remove();
        }
    }
}
