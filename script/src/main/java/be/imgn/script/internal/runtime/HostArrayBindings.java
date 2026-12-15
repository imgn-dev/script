package be.imgn.script.internal.runtime;

import be.imgn.script.internal.runtime.support.Meter;
import be.imgn.script.internal.vm.EngineDefinitions;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// The host arrays of one VM (milestone 5 design 6.4): one [HostArrayBinding] per host array its engine declares, in
/// declaration order, created with the VM.
public final class HostArrayBindings {

    private final Map<String, HostArrayBinding> bindings = new LinkedHashMap<>();

    /// Creates the bindings of the host arrays `definitions` declares, in a VM metered by `meter`, `null` if it is
    /// unmetered: the copies of their storages count in the VM's size.
    HostArrayBindings(EngineDefinitions definitions, @Nullable Meter meter) {
        for (var signature : definitions.hostArrays()) {
            bindings.put(signature.name(), new HostArrayBinding(signature, this, meter));
        }
    }

    /// Returns the host array `name`, or `null` if the engine declares none of that name.
    public @Nullable HostArrayBinding get(String name) {
        return bindings.get(name);
    }

    /// Returns every host array, in declaration order.
    public List<HostArrayBinding> all() {
        return List.copyOf(bindings.values());
    }

    /// Returns the host array other than `binding` that `array` is bound to, or `null` if there is none.
    @Nullable
    HostArrayBinding otherHolderOf(Object array, HostArrayBinding binding) {
        for (var other : bindings.values()) {
            if (other != binding && other.holds(array)) {
                return other;
            }
        }
        return null;
    }
}
