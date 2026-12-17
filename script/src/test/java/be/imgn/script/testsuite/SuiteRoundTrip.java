package be.imgn.script.testsuite;

import be.imgn.script.Migration;
import be.imgn.script.Mismatch;
import be.imgn.script.StateMismatchException;
import be.imgn.script.Vm;
import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.runtime.VmInvariants;
import be.imgn.script.internal.runtime.VmRuntime;
import be.imgn.script.internal.save.SaveDecoder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/// What the test host keeps of one run of a test file so that it can save its VM and restore the save into a
/// new VM (milestone 7 design 16.6, plan refinement 10): the fixture objects the saves hold, the setup steps
/// that declared host bindings with the objects they created, the modules installed, in order, and the
/// migration of the restores.
final class SuiteRoundTrip {

    private final FixtureObjects objects = new FixtureObjects();
    private final List<Binding> bindings = new ArrayList<>();
    private final List<CompilationResult> installed = new ArrayList<>();
    private final SuiteMigration migration = new SuiteMigration();

    /// Notes that `step` was performed, creating `instance` for a `// setup: object` step.
    void recordBinding(SetupStep step, @Nullable Object instance) {
        bindings.add(new Binding(step, instance));
    }

    /// Returns the steps performed so far, in order, each with the object it created.
    List<Binding> bindings() {
        return List.copyOf(bindings);
    }

    /// Notes that the module `compiled` was installed.
    void recordInstalled(CompilationResult compiled) {
        installed.add(compiled);
    }

    /// Notes that the reload of `reloaded` succeeded: each replaces the installed module of its name, in its
    /// place, or comes after the others (milestone 7 design 11.1).
    void recordReloaded(List<CompilationResult> reloaded) {
        for (var module : reloaded) {
            var replaced = false;
            for (var index = 0; index < installed.size(); index++) {
                if (installed.get(index).moduleName().equals(module.moduleName())) {
                    installed.set(index, module);
                    replaced = true;
                }
            }
            if (!replaced) {
                installed.add(module);
            }
        }
    }

    /// Notes that the file goes on in a VM restored with `modules`, on which the host performed the steps of
    /// `newBindings`.
    void recordRestored(List<CompilationResult> modules, List<Binding> newBindings) {
        installed.clear();
        installed.addAll(modules);
        bindings.clear();
        bindings.addAll(newBindings);
    }

    /// Returns the migration of the reloads and restores.
    Migration migration() {
        return migration;
    }

    /// Adds `answer` to the migration of the restores.
    void addAnswer(MigrationAnswer answer) {
        migration.add(answer);
    }

    /// Saves `vm`, its Java objects written by their ids.
    ///
    /// @throws IllegalStateException if the VM refuses to save (`cannot save: ...`)
    byte[] save(Vm vm) {
        return objects.during(vm::save);
    }

    /// Returns the save of the state of the modules `modules` of `vm` (`vm.save(Set)`), with this run's fixture
    /// codecs.
    byte[] save(Vm vm, Set<String> modules) {
        return objects.during(() -> vm.save(modules));
    }

    /// Restores `bytes`, a save of this run, into the new VM of `runtime`, on which the host declared its
    /// bindings again, with the modules installed so far; prints each entry of the restore's report as
    /// `migration: DESCRIPTION` into `output`; then checks the restored VM: its invariants, and that it saves
    /// `bytes` again.
    ///
    /// @return the restore's report
    /// @throws TestScriptException if a mismatch is left unresolved, after printing each, or the restored VM
    ///     saves other bytes
    List<Mismatch> restore(Vm vm, VmRuntime runtime, byte[] bytes, Consumer<String> output) {
        return restore(vm, runtime, bytes, null, output);
    }

    /// Restores `bytes`, a save of the state of the modules `saved` of this run, or of all of them if it is
    /// `null`, as [#restore(Vm, VmRuntime, byte\[\], Consumer)] does, checking that the restored VM saves the
    /// same bytes of the same modules.
    List<Mismatch> restore(
            Vm vm, VmRuntime runtime, byte[] bytes, @Nullable Set<String> saved, Consumer<String> output) {
        var directory = SaveDecoder.parse(bytes);
        List<Mismatch> report;
        try {
            report = objects.during(() -> runtime.restore(bytes, directory, installed, migration));
        } catch (StateMismatchException unresolved) {
            unresolved.unresolved().forEach(mismatch -> output.accept("migration: " + mismatch.description()));
            var failure = new TestScriptException("the restore failed: " + unresolved.getMessage());
            failure.initCause(unresolved);
            throw failure;
        }
        report.forEach(mismatch -> output.accept("migration: " + mismatch.description()));
        VmInvariants.check(vm);
        var again = saved == null ? save(vm) : save(vm, saved);
        if (!Arrays.equals(bytes, again)) {
            throw new TestScriptException("the restored VM saves other bytes than the save it was restored from: "
                    + Arrays.mismatch(bytes, again) + " is the first byte that differs, of " + bytes.length + " and "
                    + again.length);
        }
        return report;
    }

    /// Restores `bytes`, a save of this run, into the new VM of `runtime` with `modules`, changed code compiled
    /// for it (milestone 7 design 10), its Java objects read by their ids, and returns the restore's report.
    ///
    /// @throws be.imgn.script.StateMismatchException if a mismatch is left unresolved
    List<Mismatch> restoreChanged(VmRuntime runtime, byte[] bytes, List<CompilationResult> modules) {
        var directory = SaveDecoder.parse(bytes);
        return objects.during(() -> runtime.restore(bytes, directory, modules, migration));
    }

    /// A setup step the host performed, with the object it created for a `// setup: object` step, `null`
    /// otherwise.
    ///
    /// @param step the step
    /// @param instance the object it created
    record Binding(SetupStep step, @Nullable Object instance) {}
}
