package be.imgn.script.internal.save;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.CompiledModule;
import be.imgn.script.Engine;
import be.imgn.script.InvalidSaveException;
import be.imgn.script.Migration;
import be.imgn.script.Mismatch;
import be.imgn.script.Resolution;
import be.imgn.script.SavedVm;
import be.imgn.script.ScriptTrap;
import be.imgn.script.Source;
import be.imgn.script.StateMismatchException;
import be.imgn.script.Vm;
import be.imgn.script.internal.runtime.VmInvariants;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/// The oracle of the hostile-input tests for `restore` (milestone 7 design 16.5, plan refinement 11): restoring
/// a save that parses into a new VM, with a migration that fails on everything or one that resolves functions
/// ([#FUNCTIONS_RESOLVED]), either throws [InvalidSaveException] or [StateMismatchException], nothing else, or
/// succeeds; then the VM's invariants hold, and its save, restored into another new VM, saves the same bytes
/// again. The restore allocates at most 64 bytes per byte of input plus a constant of the target: what restoring
/// the target's own seed allocates, which counts the installation of its modules, plus the constant of
/// [ParseOracle]. Any other throwable escapes to the test, which fails.
final class RestoreOracle {

    /// The migration of the hostile restores (m26).
    static final Migration FAIL_EVERYTHING = _ -> Resolution.fail();

    /// The migration of every other sampled hostile restore: it binds what it can of the functions a changed
    /// save names (milestone 7 design B2, B6), accepting every substitution and making every missing function
    /// unavailable, and fails everything else, so that a forged fingerprint, kind, enclosing chain or capture
    /// list also reaches the bound and unavailable values of a restored VM.
    static final Migration FUNCTIONS_RESOLVED = mismatch -> switch (mismatch) {
        case Mismatch.LambdaSubstituted _ -> Resolution.accept();
        case Mismatch.FunctionMissing _ -> Resolution.unavailable();
        default -> Resolution.fail();
    };

    /// The ticks a VM restored again runs.
    private static final int TICKS = 3;

    /// The seconds of a tick of a 60 Hz game.
    private static final float FRAME = 1f / 60;

    /// Looked up only, never iterated.
    private static final IdentityHashMap<SaveSeeds.Seed, Target> TARGETS = new IdentityHashMap<>();

    private static @Nullable Target empty;

    private RestoreOracle() {}

    /// Returns the migration of the `index`th sampled hostile restore: alternately [#FAIL_EVERYTHING] and
    /// [#FUNCTIONS_RESOLVED].
    static Migration sampleMigration(int index) {
        return index % 2 == 0 ? FAIL_EVERYTHING : FUNCTIONS_RESOLVED;
    }

    /// Returns the target of `seed`, made the first time: its modules compiled once, and its constant measured.
    static synchronized Target targetOf(SaveSeeds.Seed seed) {
        var target = TARGETS.get(seed);
        if (target == null) {
            target = Target.of(seed.engine(), seed.host(), seed.sources(), seed.bytes());
            TARGETS.put(seed, target);
        }
        return target;
    }

    /// Returns the target of new VMs of `engine` that `host` prepares, with the modules `sources`: its constant
    /// measured by restoring the save of a VM loaded with them, a test module's state as its initialisers leave
    /// it.
    static Target targetOf(Engine engine, Consumer<Vm> host, List<Source> sources) {
        var vm = engine.newVm(_ -> {});
        host.accept(vm);
        vm.loadAll(sources);
        return Target.of(engine, host, sources, vm.save());
    }

    /// Returns the target of new VMs of an engine without declarations, with no module: what a hand-written
    /// save is restored into.
    static synchronized Target emptyTarget() {
        if (empty == null) {
            empty = targetOf(Engine.builder().build(), _ -> {}, List.of());
        }
        return empty;
    }

    /// Restores `bytes`, which must parse, into a new VM of `target`, and returns the exception the restore
    /// threw, or `null` if it succeeded, after the checks of the oracle.
    static @Nullable RuntimeException restore(Target target, byte[] bytes) {
        return restored(target, bytes, FAIL_EVERYTHING).failure();
    }

    /// Restores as [#restore(Target, byte[])] does, with the migration `migration`, and returns the VM and the
    /// exception, for the hand-written cases whose resolutions are restored too.
    static Outcome restored(Target target, byte[] bytes, Migration migration) {
        var save = SavedVm.parse(bytes);
        var first = new Measured(target, save, migration);
        var measured = first;
        if (first.allocated > target.bound(bytes.length)) {
            // The first run of a code path links its call sites and loads its classes once per JVM. The run again
            // measures allocation only: its work, the same, is not the restore's.
            measured = WorkMeter.unmetered(() -> new Measured(target, save, migration));
        }
        assertThat(measured.allocated)
                .as("bytes allocated restoring %d bytes", bytes.length)
                .isLessThanOrEqualTo(target.bound(bytes.length));
        if (first.failure == null) {
            checkRestored(target, first.vm);
        }
        return new Outcome(first.vm, first.failure);
    }

    /// Checks a VM a hostile save restored into: its invariants, and that its save, restored again, saves the
    /// same bytes; then that the VM restored again, every module enabled, runs [#TICKS] ticks with its invariants
    /// holding after each, a trap of a tick included, and that its save then round-trips too (milestone 10: the
    /// restored coroutines run). Under a meter, the first restore again counts, the one after the ticks not; each
    /// save is bounded apart, by the bytes it writes ([WorkMeter#measureSave(Supplier)]), so that a restore's
    /// budget does not pay for the oracle's saves.
    private static void checkRestored(Target target, Vm vm) {
        VmInvariants.check(vm);
        var saved = WorkMeter.measureSave(vm::save);
        var again = checkRoundTrip(target, saved);
        for (var module : target.modules()) {
            again.enableModule(module.moduleName());
        }
        VmInvariants.check(again);
        for (var tick = 0; tick < TICKS; tick++) {
            try {
                again.advance(FRAME);
            } catch (ScriptTrap _) {
                // A restored coroutine may trap: the tick ends it, and the VM goes on.
            }
            VmInvariants.check(again);
        }
        WorkMeter.unmetered(() -> checkRoundTrip(target, WorkMeter.measureSave(again::save)));
    }

    /// Restores `saved` into a new VM of `target`, checks that the restore reports nothing, that the VM's
    /// invariants hold and that its save is `saved` again, and returns the VM.
    private static Vm checkRoundTrip(Target target, byte[] saved) {
        var again = target.newVm();
        assertThat(again.restore(SavedVm.parse(saved), target.modules(), FAIL_EVERYTHING))
                .as("the report of restoring a restored VM's save")
                .isEmpty();
        VmInvariants.check(again);
        assertThat(WorkMeter.measureSave(again::save))
                .as("the save of the VM restored again")
                .isEqualTo(saved);
        return again;
    }

    /// What a restore under the oracle gave.
    ///
    /// @param vm the VM restored into: restored if `failure` is `null`, else unchanged
    /// @param failure the exception the restore threw, or `null`
    record Outcome(Vm vm, @Nullable RuntimeException failure) {}

    /// What a hostile save is restored into: new VMs of an engine, prepared by the host, and modules compiled
    /// once for them.
    ///
    /// @param engine the engine
    /// @param host what the host declares on each VM before the restore
    /// @param modules the modules, compiled for a VM the host prepared
    /// @param constant the bytes a restore may allocate whatever its input
    record Target(Engine engine, Consumer<Vm> host, List<CompiledModule> modules, long constant) {

        /// Returns the target of the VMs of `engine` that `host` prepares, with the modules `sources`, its
        /// constant measured by restoring `seed`, a save of these modules, twice.
        static Target of(Engine engine, Consumer<Vm> host, List<Source> sources, byte[] seed) {
            var compiling = engine.newVm(_ -> {});
            host.accept(compiling);
            var modules = engine.compileAll(sources, compiling.definitions());
            var measuring = new Target(engine, host, modules, 0);
            var save = SavedVm.parse(seed);
            new Measured(measuring, save, FAIL_EVERYTHING).requireRestored();
            var warm = new Measured(measuring, save, FAIL_EVERYTHING).requireRestored();
            return new Target(engine, host, modules, warm.allocated + ParseOracle.ALLOCATION_CONSTANT);
        }

        Vm newVm() {
            var vm = engine.newVm(_ -> {});
            host.accept(vm);
            return vm;
        }

        long bound(int length) {
            return ParseOracle.bound(length) - ParseOracle.ALLOCATION_CONSTANT + constant;
        }
    }

    /// One restore into a new VM of a target, and what it allocated on this thread.
    private static final class Measured {

        private final Vm vm;
        private final @Nullable RuntimeException failure;
        private final long allocated;

        Measured(Target target, SavedVm save, Migration migration) {
            vm = target.newVm();
            RuntimeException thrown = null;
            var before = AllocationMeter.allocatedBytes();
            try {
                vm.restore(save, target.modules(), migration);
            } catch (InvalidSaveException | StateMismatchException exception) {
                thrown = exception;
            }
            allocated = AllocationMeter.allocatedBytes() - before;
            failure = thrown;
            if (thrown != null) {
                // Phase 1 failed: the VM is unchanged and usable.
                VmInvariants.check(vm);
            }
        }

        Measured requireRestored() {
            assertThat(failure).as("the restore of a seed").isNull();
            return this;
        }
    }
}
