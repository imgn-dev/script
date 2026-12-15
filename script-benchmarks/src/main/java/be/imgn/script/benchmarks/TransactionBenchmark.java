package be.imgn.script.benchmarks;

import be.imgn.script.Vm;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

/// Transactional calls (milestone 8 design 10) in a VM that holds the [RealisticState] with its opted-in host array
/// `terrain` of 200 KB, and, in the rows named `WithoutHostArray`, in one without it:
///
/// - **empty**: a transaction whose action does nothing, which commits: what a transaction costs by itself, the
///   retains and releases of its roots and the copy of the opted-in host arrays;
/// - **oneListChanged**: a transaction whose action changes one entity of the list of 5,000, which the transaction
///   holds, so the change copies the list, then commits;
/// - **rollback**: a transaction whose action writes one `i32` cell, then throws, which rolls it back with clean
///   counts.
///
/// The actions call the module `world` through function handles, as a host's update loop does.
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
public class TransactionBenchmark {

    /// The entity the action of `oneListChanged` changes.
    private static final int HURT_ENTITY = 7;

    private final Transactions withHostArray = new Transactions(true);

    private final Transactions withoutHostArray = new Transactions(false);

    /// A transaction that does nothing.
    @Benchmark
    public void empty() {
        withHostArray.empty();
    }

    /// A transaction that changes one entity.
    @Benchmark
    public void oneListChanged() {
        withHostArray.oneListChanged();
    }

    /// A transaction that writes one cell, then is rolled back by the host.
    ///
    /// @return whether it was rolled back
    @Benchmark
    public boolean rollback() {
        return withHostArray.rollback();
    }

    /// [#empty()] without the host array.
    @Benchmark
    public void emptyWithoutHostArray() {
        withoutHostArray.empty();
    }

    /// [#oneListChanged()] without the host array.
    @Benchmark
    public void oneListChangedWithoutHostArray() {
        withoutHostArray.oneListChanged();
    }

    /// [#rollback()] without the host array.
    ///
    /// @return whether it was rolled back
    @Benchmark
    public boolean rollbackWithoutHostArray() {
        return withoutHostArray.rollback();
    }

    /// A VM holding the realistic state, and the actions of its transactions.
    private static final class Transactions {

        private final Vm vm;
        private final Abort abort = new Abort();
        private final Runnable hurt;
        private final Runnable aborted;

        /// Loads and populates the realistic state, with the host array `terrain` if `terrain`.
        Transactions(boolean terrain) {
            var builder = RealisticState.engineBuilder();
            if (terrain) {
                builder = RealisticState.declareTerrain(builder);
            }
            vm = RealisticState.loaded(builder.build());
            if (terrain) {
                RealisticState.bindTerrain(vm);
            }
            RealisticState.populate(vm);
            var hurtEntity = vm.function("world", "hurt", IntConsumer.class);
            var countHurt = vm.function("world", "countHurt", Runnable.class);
            hurt = () -> hurtEntity.accept(HURT_ENTITY);
            aborted = () -> {
                countHurt.run();
                throw abort;
            };
        }

        void empty() {
            vm.transaction(Transactions::nothing);
        }

        void oneListChanged() {
            vm.transaction(hurt);
        }

        /// The action of `empty`.
        private static void nothing() {
            // A transaction whose action makes no call.
        }

        boolean rollback() {
            try {
                vm.transaction(aborted);
                return false;
            } catch (Abort expected) {
                return true;
            }
        }
    }

    /// The host exception that rolls a transaction back, without a stack trace.
    private static final class Abort extends RuntimeException {

        private static final long serialVersionUID = 1L;

        Abort() {
            super("abort", null, false, false);
        }
    }
}
