package be.imgn.script.internal.runtime;

import be.imgn.script.Vm;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.runtime.support.FunctionSlot;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.vm.Cells;
import be.imgn.script.internal.vm.GlobalEntry;
import be.imgn.script.internal.vm.Signature;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;

/// Every holder of a VM that a reload's journal covers (milestone 7 design 11.5), recorded so that a test
/// compares the VM before a reload with the VM after the reload's rollback, by identity where the holder is an
/// object and by value where it is a value: the definitions (records, permissions, entries with their
/// retirement, bridge, dependants, cells and call-site targets) and the module interfaces; the module records
/// and the installation counter; each module's script and host call sites with their targets, and its cells
/// with their values; every slot of the modules' installations, of the VM's values of global paths and of the
/// function values the roots reach, with its identity, target, callee, retirement and the description kept of
/// its function if it is retired; the VM's values of global paths; each event registry's array, counter and
/// entries' handlers; whether the redefinition switch point is valid; the generator; and the writable host
/// variables. The switch point is compared by validity only: one that was invalidated cannot be valid again, so
/// a rollback replaces it.
public final class LinkageSnapshot {

    private final List<Holder> holders;

    private LinkageSnapshot(List<Holder> holders) {
        this.holders = List.copyOf(holders);
    }

    /// Records the holders of `vm`.
    public static LinkageSnapshot of(Vm vm) {
        var runtime = ApiAccess.factory().runtimeOf(vm);
        var holders = new ArrayList<Holder>();
        addDefinitions(runtime, holders);
        addModules(runtime, holders);
        addSlots(runtime, holders);
        addRegistries(runtime, holders);
        holders.add(value(
                "switch point valid",
                !runtime.globals().redefinitionSwitchPoint().hasBeenInvalidated()));
        holders.add(value("generator", runtime.random().state()));
        for (var entry : runtime.globals().writableHostVariables()) {
            var cells = entry.scalarCells().isEmpty() ? List.of(entry.cell()) : entry.scalarCells();
            for (var cell : cells) {
                holders.add(value("host variable " + entry.record().path(), Cells.get(cell)));
            }
        }
        return new LinkageSnapshot(holders);
    }

    private static void addDefinitions(VmRuntime runtime, List<Holder> holders) {
        var globals = runtime.globals();
        for (var record : globals.scope().definitions()) {
            var path = record.path();
            holders.add(identity("definition " + path, record));
            holders.add(value("permission " + path, globals.scope().replacementPermission(path)));
            var entry = globals.entry(path);
            if (entry != null) {
                addEntry(path, entry, holders);
            }
        }
        for (var moduleInterface : globals.scope().moduleInterfaces()) {
            holders.add(identity("interface " + moduleInterface.moduleName(), moduleInterface));
        }
    }

    private static void addEntry(String path, GlobalEntry entry, List<Holder> holders) {
        holders.add(identity("entry " + path, entry));
        holders.add(identity("entry record " + path, entry.record()));
        holders.add(value("retired by " + path, entry.retiredBy()));
        holders.add(identity("bridge " + path, entry.structBridge()));
        holders.add(value("dependants " + path, entry.dependants()));
        for (var cell : entry.scalarCells()) {
            holders.add(identity("scalar cell " + path, cell));
        }
        if (entry.record().signature() instanceof Signature.VariableSignature
                && entry.scalarCells().isEmpty()) {
            holders.add(identity("cell " + path, entry.cell()));
        }
        if (entry.record().signature() instanceof Signature.CallableSignature) {
            holders.add(identity("call site " + path, entry.callSite()));
            holders.add(identity("call site target " + path, entry.callSite().getTarget()));
        }
    }

    private static void addModules(VmRuntime runtime, List<Holder> holders) {
        holders.add(value("installations", runtime.lastInstallation()));
        for (var module : runtime.modules()) {
            var name = module.name();
            holders.add(identity("module " + name, module));
            var links = module.links();
            for (var call : new TreeMap<>(links.callSites()).entrySet()) {
                var methodName = call.getKey();
                var site = call.getValue();
                holders.add(identity(name + " script call site " + methodName, site));
                holders.add(identity(name + " script call site target " + methodName, site.getTarget()));
            }
            var calls = module.exportedFunctions();
            for (var functionName : new TreeSet<>(calls.keySet())) {
                if (calls.get(functionName) instanceof HostCalls.ExportedCall.Callable callable) {
                    holders.add(identity(name + " host call site " + functionName, callable.callSite()));
                    holders.add(identity(
                            name + " host call site target " + functionName,
                            callable.callSite().getTarget()));
                }
            }
            for (var variable : module.schema().variables()) {
                for (var cellName : variable.cellNames()) {
                    var cell = links.cell(cellName);
                    holders.add(identity(name + " cell " + cellName, cell));
                    holders.add(cellValue(name + " cell value " + cellName, Cells.get(cell)));
                }
            }
        }
    }

    private static void addSlots(VmRuntime runtime, List<Holder> holders) {
        var slots = new ArrayList<>(VmInvariants.slotsOf(runtime).slots());
        var pathValues = runtime.pathValuesCopy();
        for (var pathValue : new TreeMap<>(pathValues).entrySet()) {
            var value = pathValue.getValue();
            holders.add(identity("path value " + pathValue.getKey(), value));
            slots.add(value.slot());
        }
        for (var found : VmCounts.count(runtime.countRoots())) {
            if (found.object() instanceof FunctionValue value) {
                slots.add(value.slot());
            }
        }
        for (var slot : slots) {
            addSlot(runtime, slot, holders);
        }
    }

    private static void addSlot(VmRuntime runtime, FunctionSlot slot, List<Holder> holders) {
        var name = "slot " + slot.displayText();
        holders.add(identity(name, slot));
        holders.add(value(name + " identity", slot.identity()));
        holders.add(value(name + " retired", slot.isRetired()));
        holders.add(identity(name + " target", slot.isLinked() ? slot.target() : null));
        holders.add(identity(name + " callee", slot.callee()));
        holders.add(value(name + " retired description", runtime.retiredFunction(slot)));
    }

    private static void addRegistries(VmRuntime runtime, List<Holder> holders) {
        for (var registry : runtime.events().registries()) {
            var name = "registry " + registry.path();
            holders.add(identity(name, registry.snapshot()));
            holders.add(value(name + " subscriptions", registry.subscriptionCount()));
            for (var entry : registry.snapshot()) {
                holders.add(identity(name + " handler of " + entry.owner(), entry.value()));
            }
        }
    }

    /// Asserts that `vm` holds what this snapshot recorded.
    ///
    /// @throws AssertionError naming each holder that differs
    public void assertSameIn(Vm vm) {
        var before = byName(holders);
        var now = byName(of(vm).holders);
        var differences = new ArrayList<String>();
        before.forEach((name, holder) -> {
            var after = now.get(name);
            if (after == null) {
                differences.add(name + ": gone");
            } else if (!holder.sameAs(after)) {
                differences.add(name + ": " + holder.value() + " before, " + after.value() + " now");
            }
        });
        now.forEach((name, holder) -> {
            if (!before.containsKey(name) && !isMemoised(name)) {
                differences.add(name + ": new");
            }
        });
        if (!differences.isEmpty()) {
            throw new AssertionError("the VM's linkage changed:\n" + String.join("\n", differences));
        }
    }

    /// Returns the holders by name, the second of a name suffixed with ` #2`, and so on, in order.
    private static Map<String, Holder> byName(List<Holder> holders) {
        var named = new LinkedHashMap<String, Holder>();
        for (var holder : holders) {
            var name = holder.name();
            for (var occurrence = 2; named.containsKey(name); occurrence++) {
                name = holder.name() + " #" + occurrence;
            }
            named.put(name, holder);
        }
        return named;
    }

    /// Returns whether a holder named `name` may be new after a reload that failed: a script call site or a
    /// function value that the batch's units link of an installed module outside the batch, made in phase 1
    /// on demand, which calls that module's own code ([VmInvariants#checkAfterReload(Vm, VmInvariants.Slots)]
    /// checks it).
    private static boolean isMemoised(String name) {
        return name.contains(" script call site ") || name.startsWith("slot ");
    }

    private static Holder identity(String name, @Nullable Object value) {
        return new Holder(name, value, true);
    }

    private static Holder value(String name, @Nullable Object value) {
        return new Holder(name, value, false);
    }

    /// A cell's value: a reference by identity, a scalar or a string by value.
    private static Holder cellValue(String name, @Nullable Object value) {
        var scalar = value == null || value instanceof Number || value instanceof Boolean || value instanceof String;
        return new Holder(name, value, !scalar);
    }

    /// One holder: its name, its value, and whether values compare by identity.
    private record Holder(String name, @Nullable Object value, boolean identity) {

        boolean sameAs(Holder other) {
            return identity ? isSameObject(value, other.value) : Objects.equals(value, other.value);
        }

        private static boolean isSameObject(@Nullable Object one, @Nullable Object other) {
            if (one == null || other == null) {
                return one == null && other == null;
            }
            var objects = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
            objects.add(one);
            return objects.contains(other);
        }
    }
}
