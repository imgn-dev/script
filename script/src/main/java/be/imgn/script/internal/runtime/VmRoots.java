package be.imgn.script.internal.runtime;

import be.imgn.script.internal.runtime.support.DeterministicRandom;
import be.imgn.script.internal.runtime.support.EventRegistry;
import be.imgn.script.internal.runtime.support.Meter;
import be.imgn.script.internal.runtime.support.ReferenceCell;
import be.imgn.script.internal.runtime.support.Scheduler;
import be.imgn.script.internal.runtime.support.StringCell;
import be.imgn.script.internal.runtime.support.Subscription;
import be.imgn.script.internal.vm.Cells;
import be.imgn.script.internal.vm.GlobalEntry;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// The roots of one VM's state (milestone 8 design TX4): the one enumeration that the save ([VmSaveView]), the
/// recount ([#countRoots()]), a reload's journal ([ReloadJournal]) and a transaction ([Transaction]) read, so
/// that they cannot disagree about what the state is. They are:
///
/// - every cell of every module variable, by module in installation order, then by variable in declaration order
///   and by scalar in layout order ([#cellsOf(InstalledModule)]);
/// - every cell of every writable host variable, by path ([#hostVariables()]);
/// - every event registry, in the order the engine declares its events, with its entries, and the restored
///   subscriptions a restore has not listed yet ([#pendingSubscriptions()]);
/// - the generator;
/// - the host arrays, those the engine opts into saves among them ([#savedHostArrays()]);
/// - the scheduler of coroutines ([#scheduler()]): the counted references its suspended coroutines hold, and the
///   results their finished owned children hold, which a transaction journals coroutine by coroutine.
///
/// A view, read when a consumer asks: it copies nothing.
final class VmRoots {

    /// The name of the root of the live coroutines' frames: not an identifier, so no module's.
    private static final String COROUTINES_ROOT = "<coroutines>";

    private final VmRuntime runtime;
    private final Map<String, InstalledModule> modules;
    private final Set<Subscription> pendingSubscriptions;

    /// Creates the roots of `runtime`, whose modules, installed or being installed, by name in the order their
    /// installations began, are `modules`, and whose restored subscriptions not listed yet are
    /// `pendingSubscriptions`.
    VmRoots(VmRuntime runtime, Map<String, InstalledModule> modules, Set<Subscription> pendingSubscriptions) {
        this.runtime = runtime;
        this.modules = modules;
        this.pendingSubscriptions = pendingSubscriptions;
    }

    /// Returns the modules installed or being installed, in the order their installations began.
    List<InstalledModule> modules() {
        return List.copyOf(modules.values());
    }

    /// Returns the cells of the variables of `module`, each named after its module and its linkage name, in
    /// declaration order, a compound variable's by scalar in layout order: the cells its state schema lists.
    static List<NamedCell> cellsOf(InstalledModule module) {
        var named = new ArrayList<NamedCell>();
        var cells = module.cells().iterator();
        for (var variable : module.schema().variables()) {
            for (var cellName : variable.cellNames()) {
                named.add(new NamedCell(module.name() + "." + cellName, cells.next()));
            }
        }
        return named;
    }

    /// Returns the writable host variables, sorted by path.
    List<GlobalEntry> hostVariables() {
        return runtime.globals().writableHostVariables();
    }

    /// Returns the cells of the host variable `entry`: one per scalar of a struct variable, in layout order, or its
    /// one cell.
    static List<Object> cellsOfHostVariable(GlobalEntry entry) {
        return entry.scalarCells().isEmpty() ? List.of(entry.cell()) : entry.scalarCells();
    }

    /// Returns the VM's scheduler of coroutines, whose list, counts and frames a transaction journals (milestone 10
    /// design 7.4).
    Scheduler scheduler() {
        return runtime.scheduler();
    }

    /// Returns the event registries, in the order the engine declares their events.
    List<EventRegistry> registries() {
        return runtime.events().registries();
    }

    /// Returns the restored subscriptions a restore has not listed in their registries yet, in saved order
    /// (milestone 7 design 10.1 phases 2 and 3); empty outside a restore.
    List<Subscription> pendingSubscriptions() {
        return List.copyOf(pendingSubscriptions);
    }

    /// Returns the generator.
    DeterministicRandom generator() {
        return runtime.random();
    }

    /// Returns every host array, in declaration order.
    List<HostArrayBinding> hostArrays() {
        return runtime.hostArrays().all();
    }

    /// Returns the host arrays whose contents are state: those the engine opts into saves (milestone 7), sorted by
    /// name.
    ///
    /// @throws IllegalStateException if the engine opts in a host array it does not declare
    List<HostArrayBinding> savedHostArrays() {
        var saved = new ArrayList<HostArrayBinding>();
        for (var name : runtime.engineState().saveConfiguration().savedHostArrays()) {
            var binding = runtime.hostArrays().get(name);
            if (binding == null) {
                throw new IllegalStateException("cannot save: the engine declares no host array '" + name + "'");
            }
            saved.add(binding);
        }
        return saved;
    }

    /// Returns the counted references outside storages (milestone 5 design 2.3), the roots of a recount and of the
    /// walk of the VM's size (milestone 8 design VS5): the VM's references to the storages of its host arrays, each
    /// named after its host array and holding its permanent pin, then the module cells, then the cells of the
    /// writable host variables, then the handlers of the active entries of the registries (milestone 6 design 9.6),
    /// then the restored subscriptions not listed yet, then the frames of the live coroutines (milestone 10 design
    /// 7.2), one root of their bytes, then one root per counted reference their slots hold while they wait (a
    /// frozen copy left out, as a string is: their bytes are the frames' fixed ones). Each cell is a root with its
    /// width, whatever it holds.
    List<VmCounts.Root> countRoots() {
        var roots = new ArrayList<VmCounts.Root>();
        for (var binding : hostArrays()) {
            roots.add(new VmCounts.Root(binding.name(), binding.storage(), 1));
        }
        for (var module : modules.values()) {
            for (var cell : cellsOf(module)) {
                roots.add(cellRoot(cell.name(), cell.cell()));
            }
        }
        for (var entry : hostVariables()) {
            var cells = cellsOfHostVariable(entry);
            for (var index = 0; index < cells.size(); index++) {
                // A struct variable's cells, one per scalar, are named by position: no two roots share a name.
                var name = cells.size() == 1
                        ? entry.record().path()
                        : entry.record().path() + "$" + index;
                roots.add(cellRoot(name, cells.get(index)));
            }
        }
        for (var registry : registries()) {
            var entries = registry.entries();
            for (var index = 0; index < entries.length; index++) {
                var value = entries[index].value();
                if (value != null) {
                    var name = "events." + registry.path() + "[" + index + "] (module " + entries[index].owner() + ")";
                    roots.add(new VmCounts.Root(name, value, 0, subscriptionBytes(entries[index])));
                }
            }
        }
        for (var subscription : pendingSubscriptions) {
            var name = "restored events." + subscription.eventPath() + " (module " + subscription.owner() + ")";
            roots.add(new VmCounts.Root(name, subscription.value(), 0, subscriptionBytes(subscription)));
        }
        addCoroutineRoots(roots);
        return roots;
    }

    /// Adds to `roots` those of the live coroutines' frames: one of their bytes, then one per counted reference
    /// their slots hold while they wait.
    private void addCoroutineRoots(List<VmCounts.Root> roots) {
        var coroutineBytes = runtime.scheduler().liveBytes();
        if (coroutineBytes > 0) {
            roots.add(new VmCounts.Root(COROUTINES_ROOT, null, 0, coroutineBytes));
        }
        for (var held : runtime.scheduler().heldReferences()) {
            roots.add(new VmCounts.Root(COROUTINES_ROOT, held));
        }
    }

    /// Returns the bytes of `entry`, an active entry of a registry, in the VM's size (milestone 8 design VS1): a
    /// subscription's, none for a declared handler, an installation constant.
    private static long subscriptionBytes(Subscription entry) {
        return entry.isSubscribed() ? Meter.SUBSCRIPTION_BYTES : 0;
    }

    /// Returns the root of `cell`, named `name`: its value and its width (milestone 8 design VS1).
    private static VmCounts.Root cellRoot(String name, Object cell) {
        Object value = null;
        if (cell instanceof StringCell string) {
            value = string.get();
        } else if (cell instanceof ReferenceCell reference) {
            value = reference.get();
        }
        return new VmCounts.Root(name, value, 0, Meter.cellWidth(cell));
    }

    /// A module variable's cell.
    ///
    /// @param name the module's name and the cell's linkage name, `game.enemies`, `game.player$position$x`
    /// @param cell the cell
    record NamedCell(String name, Object cell) {}

    /// A cell and the value it held when it was recorded, which a rollback writes back.
    ///
    /// @param cell the cell
    /// @param value its value then, boxed
    record RecordedCell(Object cell, @Nullable Object value) {

        /// Records `cell`'s value.
        static RecordedCell of(Object cell) {
            return new RecordedCell(cell, Cells.get(cell));
        }

        /// Records the value of every cell of every writable host variable of `roots`.
        static List<RecordedCell> hostVariablesOf(VmRoots roots) {
            var recorded = new ArrayList<RecordedCell>();
            for (var entry : roots.hostVariables()) {
                for (var cell : cellsOfHostVariable(entry)) {
                    recorded.add(of(cell));
                }
            }
            return recorded;
        }

        /// Writes the recorded value back into the cell.
        void writeBack() {
            Cells.set(cell, value);
        }
    }

    /// A registry's array of entries and its number of subscriptions made, as recorded before a change that may be
    /// rolled back (milestone 7 design 11.5, milestone 8 design TX4).
    static final class RecordedRegistry {

        private final EventRegistry registry;

        /// The registry's array, never changed: the registry replaces it.
        private final Subscription[] entries;

        private final long subscriptions;

        private RecordedRegistry(EventRegistry registry) {
            this.registry = registry;
            this.entries = registry.entries();
            this.subscriptions = registry.subscriptionCount();
        }

        /// Records every registry of `roots`, in their order.
        static List<RecordedRegistry> allOf(VmRoots roots) {
            var recorded = new ArrayList<RecordedRegistry>();
            for (var registry : roots.registries()) {
                recorded.add(new RecordedRegistry(registry));
            }
            return recorded;
        }

        EventRegistry registry() {
            return registry;
        }

        /// Returns the recorded entries, in dispatch order: the registry's former array, which the caller does not
        /// change.
        Subscription[] entries() {
            return entries;
        }

        /// Returns the number of subscriptions made when the registry was recorded: every subscription made since
        /// has a sequence number at least this.
        long subscriptions() {
            return subscriptions;
        }

        /// Puts the registry's array and counter back, without the entries cancelled since
        /// ([EventRegistry#reinstate(Subscription[], long)]).
        void reinstate() {
            registry.reinstate(entries, subscriptions);
        }
    }
}
