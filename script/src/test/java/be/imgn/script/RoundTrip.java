package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.internal.runtime.VmInvariants;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/// A VM saved and restored into a new VM of the same engine, with the same modules compiled for it (milestone 7
/// design 16.1): the host declares the same bindings on both, the restored VM's checks hold, and saving it gives
/// the bytes it was restored from. Both VMs print into their own list, so that a test continues both and compares.
final class RoundTrip {

    private final Engine engine;
    private final Consumer<Vm> host;
    private final List<Source> sources;
    private final List<String> originalOutput = new ArrayList<>();
    private final List<String> restoredOutput = new ArrayList<>();
    private final Vm original;
    private byte[] bytes = new byte[0];
    private List<Mismatch> report = List.of();
    private Vm restored;

    private RoundTrip(Engine engine, Consumer<Vm> host, List<Source> sources) {
        this.engine = engine;
        this.host = host;
        this.sources = List.copyOf(sources);
        this.original = engine.newVm(originalOutput::add);
        host.accept(original);
        original.loadAll(sources);
        this.restored = original;
    }

    /// Returns a VM of `engine`, which `host` prepared, with the modules `sources`, `name: text` each, loaded.
    static RoundTrip of(Engine engine, Consumer<Vm> host, String... sources) {
        var list = new ArrayList<Source>();
        for (var source : sources) {
            var colon = source.indexOf(':');
            list.add(Source.of(source.substring(0, colon).strip() + ".script", source.substring(colon + 1)));
        }
        return new RoundTrip(engine, host, list);
    }

    static RoundTrip of(Engine engine, String... sources) {
        return of(engine, _ -> {}, sources);
    }

    /// Returns the VM saved.
    Vm original() {
        return original;
    }

    /// Returns the restored VM, the original before [#saveAndRestore()].
    Vm restored() {
        return restored;
    }

    List<String> originalOutput() {
        return originalOutput;
    }

    List<String> restoredOutput() {
        return restoredOutput;
    }

    byte[] bytes() {
        return bytes.clone();
    }

    List<Mismatch> report() {
        return report;
    }

    /// Saves the original VM and restores it into a new VM, then checks the restored VM: its invariants, and
    /// that saving it gives the same bytes.
    RoundTrip saveAndRestore() {
        bytes = original.save();
        var vm = engine.newVm(restoredOutput::add);
        host.accept(vm);
        report = vm.restore(SavedVm.parse(bytes), engine.compileAll(sources, vm.definitions()));
        restored = vm;
        VmInvariants.check(vm);
        assertThat(vm.save()).as("the save of the restored VM").isEqualTo(bytes);
        return this;
    }

    /// Calls the exported function `function` of module `module` in both VMs, with `arguments`, and checks that
    /// both print the same and return the same, then that both save the same bytes.
    RoundTrip callBoth(String module, String function, Object... arguments) {
        var printedBefore = originalOutput.size();
        var restoredBefore = restoredOutput.size();
        var expected = original.call(module, function, arguments);
        var actual = restored.call(module, function, arguments);
        assertThat(actual).as("the result of %s.%s", module, function).isEqualTo(expected);
        assertThat(restoredOutput.subList(restoredBefore, restoredOutput.size()))
                .as("what %s.%s printed", module, function)
                .isEqualTo(originalOutput.subList(printedBefore, originalOutput.size()));
        assertSameState();
        return this;
    }

    /// Raises the event `path` with `arguments` in both VMs, and checks that both print the same and save the same
    /// bytes.
    RoundTrip raiseBoth(String path, Object... arguments) {
        var printedBefore = originalOutput.size();
        var restoredBefore = restoredOutput.size();
        original.raise(path, arguments);
        restored.raise(path, arguments);
        assertThat(restoredOutput.subList(restoredBefore, restoredOutput.size()))
                .as("what raising %s printed", path)
                .isEqualTo(originalOutput.subList(printedBefore, originalOutput.size()));
        assertSameState();
        return this;
    }

    /// Advances both VMs by `seconds`, running their coroutines, and checks that both print the same and save the
    /// same bytes.
    RoundTrip advanceBoth(float seconds) {
        var printedBefore = originalOutput.size();
        var restoredBefore = restoredOutput.size();
        original.advance(seconds);
        restored.advance(seconds);
        assertThat(restoredOutput.subList(restoredBefore, restoredOutput.size()))
                .as("what advancing printed")
                .isEqualTo(originalOutput.subList(printedBefore, originalOutput.size()));
        assertSameState();
        return this;
    }

    /// Checks that both VMs save the same bytes and that the restored VM's invariants hold.
    RoundTrip assertSameState() {
        VmInvariants.check(restored);
        assertThat(restored.save()).as("the restored VM's save").isEqualTo(original.save());
        return this;
    }
}
