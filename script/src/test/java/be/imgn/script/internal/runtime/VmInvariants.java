package be.imgn.script.internal.runtime;

import be.imgn.script.Vm;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.compiler.ExportedFunction;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.runtime.support.CoroutineFrame;
import be.imgn.script.internal.runtime.support.CoroutineHandle;
import be.imgn.script.internal.runtime.support.Counted;
import be.imgn.script.internal.runtime.support.FunctionSlot;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.runtime.support.ModuleIndex;
import be.imgn.script.internal.runtime.support.PinStack;
import be.imgn.script.internal.runtime.support.ReferenceCell;
import be.imgn.script.internal.runtime.support.Storage;
import be.imgn.script.internal.runtime.support.Subscription;
import be.imgn.script.internal.save.IdentityTable;
import be.imgn.script.internal.vm.GlobalEntry;
import be.imgn.script.internal.vm.ModuleExport;
import be.imgn.script.internal.vm.ModuleStateSchema;
import be.imgn.script.internal.vm.Signature;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleInfo;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MutableCallSite;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/// The test oracle of value semantics (milestone 5 design 13, plan refinements 4 and 7; milestone 6 design 3,
/// F11 rule 8): it recounts a VM's counted objects, storages and function values, from its roots with
/// [VmCounts#count(List)] and checks the counters against what it found.
///
/// - [#check(Vm)], after a call from the host: each reachable mortal storage's or function value's `holders`
///   equals its counted references, each immortal storage's is [Integer#MAX_VALUE], `pins` is 0 (1 for a host
///   array's storage, its permanent pin) and `lends` 0, no reachable function value is scoped or popped, the
///   pin stack and the arena are empty, each installation's empty storage is immortal, empty and an empty
///   constant, the value behind each proxy an installation constant caches reaches immortal objects only, and
///   no counted object reaches itself; each registry entry is active, in its event's registry once, owned by a
///   module whose installation number it carries, in installation order, and each active subscription a module
///   variable, a storage or a capture holds is in its event's registry (milestone 7 design 10.2). When the
///   counts are dirty (an `Error` or a trap left them too high,
///   until the next host entry recounts), `holders` need only be at least the references found.
///   In a metered VM with exact counts, the VM size the meter accounted equals the size the walk finds
///   (milestone 8 design VS5); in every VM, no dispatch record is left (design ED2).
/// - [#checkMidCall(Vm)], between statements of a running script: each counted object's `holders` is at least
///   its references from the roots plus the pin stack's counting protections of it (counted locals are
///   invisible from here), `pins` and `lends` are the numbers of the pin stack's pins (plus a host array's
///   permanent pin) and loans of it, the arena's top is the number of scoped entries on the pin stack, each of
///   which holds a scoped value, no function value reachable from the roots is scoped or popped, and no counted
///   object reaches itself.
///
/// A failure throws an [AssertionError] that names each object by its path from its root.
public final class VmInvariants {

    private VmInvariants() {}

    /// Checks `vm` after a call from the host, as the class comment says.
    ///
    /// @throws AssertionError if an invariant does not hold
    public static void check(Vm vm) {
        var runtime = ApiAccess.factory().runtimeOf(vm);
        checkState(stateOf(runtime));
        checkRegistries(runtime);
        checkSize(runtime);
        checkModuleIndices(runtime);
        checkSubscriptionCounts(runtime);
        checkEndedCoroutines(runtime);
        checkCoroutineCounts(runtime);
        var dispatches = runtime.entryState().dispatches();
        if (!dispatches.isIdle()) {
            throw new AssertionError("the dispatch stack holds " + dispatches.depth()
                    + " records between calls, or a registry still notes an entry it calls");
        }
    }

    /// Checks the subscription counts of `runtime` (milestone 8 design AL7, plan refinement 18): each index's count
    /// is the number of active subscribed entries its module owns in the registries, and, in a metered VM, at most
    /// the cap.
    static void checkSubscriptionCounts(VmRuntime runtime) {
        var violations = new ArrayList<String>();
        var counts = runtime.events().subscriptionCounts();
        var active = new int[runtime.faults().lastIndex() + 1];
        for (var registry : runtime.events().registries()) {
            for (var entry : registry.entries()) {
                if (entry.isSubscribed() && !entry.isCancelled()) {
                    active[entry.ownerIndex()]++;
                }
            }
        }
        for (var index = 0; index < active.length; index++) {
            if (counts.count(index) != active[index]) {
                violations.add("the module of index " + index + " owns " + active[index]
                        + " active subscriptions, but its count is " + counts.count(index));
            }
            if (runtime.meter() != null && active[index] > counts.cap()) {
                violations.add("the module of index " + index + " owns " + active[index]
                        + " subscriptions, more than the cap " + counts.cap());
            }
        }
        failOn(violations);
    }

    /// Checks the module indices of `runtime` (milestone 8 design ED1, plan refinement 17): each module has its own,
    /// never [ModuleIndex#NONE]; each slot of a module carries its module's index, or `NONE` once retired; each
    /// entry of a registry its owner's, and its handler's slot the index of its function's module, or of the path's
    /// publisher, or `NONE`; each published path's holder its publisher's; and a set disabled flag belongs to an
    /// installed module.
    static void checkModuleIndices(VmRuntime runtime) {
        var violations = new ArrayList<String>();
        // Looked up only.
        var indices = new HashMap<String, Integer>();
        var taken = new HashSet<Integer>();
        for (var module : runtime.modules()) {
            var index = module.links().moduleIndex();
            indices.put(module.name(), index);
            if (index == ModuleIndex.NONE || !taken.add(index)) {
                violations.add("module " + module.name() + " has the index " + index + ", NONE or another's");
            }
            for (var slot : module.links().ownSlots()) {
                checkSlotIndex(slot, slot.isRetired() ? ModuleIndex.NONE : index, violations);
            }
        }
        checkPathAndEntryIndices(runtime, indices, violations);
        for (var index : runtime.faults().disabledIndices()) {
            if (!indices.containsValue(index)) {
                violations.add("the disabled flag of index " + index + " is set, which no installed module has");
            }
        }
        failOn(violations);
    }

    /// Checks the indices of the published paths and of the registries' entries of `runtime`, whose modules have
    /// the indices `indices`, by name.
    private static void checkPathAndEntryIndices(
            VmRuntime runtime, Map<String, Integer> indices, List<String> violations) {
        for (var entry : runtime.globals().moduleEntries()) {
            var publisher = indices.getOrDefault(entry.record().module(), ModuleIndex.NONE);
            if (entry.publisherIndex().value() != publisher) {
                violations.add("the path " + entry.record().path() + " holds the index "
                        + entry.publisherIndex().value() + ", its publisher " + publisher);
            }
        }
        for (var registry : runtime.events().registries()) {
            for (var entry : registry.entries()) {
                if (entry.ownerIndex() != indices.getOrDefault(entry.owner(), -1)) {
                    violations.add("an entry of events." + registry.path() + " carries the index " + entry.ownerIndex()
                            + ", its owner " + entry.owner() + " another");
                }
                var value = entry.value();
                if (value != null && value.slot().pathIndex() == null) {
                    var slot = value.slot();
                    var expected = slot.isRetired()
                            ? ModuleIndex.NONE
                            : indices.getOrDefault(slot.identity().module(), ModuleIndex.NONE);
                    checkSlotIndex(slot, expected, violations);
                }
            }
        }
    }

    private static void checkSlotIndex(FunctionSlot slot, int expected, List<String> violations) {
        if (slot.moduleIndex() != expected) {
            violations.add("the slot of " + slot.displayText() + " carries the index " + slot.moduleIndex() + ", not "
                    + expected);
        }
    }

    /// Checks that the VM size a metered VM accounted equals the size the walk of its state finds (milestone 8
    /// design VS5): a place that stores data without accounting it, or drops data without taking it back,
    /// makes them differ. Dirty counts are exempt: the next host entry recounts, which sets the size by the walk.
    static void checkSize(VmRuntime runtime) {
        var meter = runtime.meter();
        if (meter == null || runtime.entryState().countsDirty()) {
            return;
        }
        var walked = VmCounts.size(runtime.countRoots());
        if (meter.size() != walked) {
            throw new AssertionError("the VM's size is wrong: accounted " + meter.size() + " bytes, but the walk of "
                    + "its state finds " + walked);
        }
    }

    /// Checks the event registries of `runtime` against its modules and the subscriptions its state holds.
    private static void checkRegistries(VmRuntime runtime) {
        var violations = new ArrayList<String>();
        var installations = new HashMap<String, Long>();
        for (var module : runtime.modules()) {
            installations.put(module.name(), module.installation());
        }
        var listed = Collections.newSetFromMap(new IdentityHashMap<Subscription, Boolean>());
        for (var registry : runtime.events().registries()) {
            var previous = 0L;
            for (var entry : registry.entries()) {
                var where = "events." + registry.path() + " (module " + entry.owner() + ")";
                if (entry.isCancelled()) {
                    violations.add(where + " lists a cancelled entry");
                }
                if (!listed.add(entry)) {
                    violations.add(where + " lists an entry twice");
                }
                if (!entry.eventPath().equals(registry.path())) {
                    violations.add(where + " lists an entry of events." + entry.eventPath());
                }
                var installation = installations.getOrDefault(entry.owner(), -1L);
                if (installation != entry.installation()) {
                    violations.add(
                            where + " carries installation " + entry.installation() + ", its module " + installation);
                }
                if (entry.installation() < previous) {
                    violations.add(where + " comes after an entry of a later installation");
                }
                previous = entry.installation();
            }
        }
        for (var held : heldSubscriptions(runtime)) {
            if (!held.isCancelled() && !listed.contains(held)) {
                violations.add("an active subscription to events." + held.eventPath() + " of module " + held.owner()
                        + " is in no registry");
            }
        }
        failOn(violations);
    }

    /// Returns the subscriptions the module variables of `runtime` hold, directly, in a storage or in a capture.
    private static List<Subscription> heldSubscriptions(VmRuntime runtime) {
        var held = new ArrayList<Subscription>();
        for (var module : runtime.modules()) {
            for (var variable : module.schema().variables()) {
                for (var cellName : variable.cellNames()) {
                    if (module.links().cell(cellName) instanceof ReferenceCell cell
                            && cell.get() instanceof Subscription subscription) {
                        held.add(subscription);
                    }
                }
            }
        }
        for (var found : VmCounts.count(runtime.countRoots())) {
            collectSubscriptions(found.object(), held);
        }
        return held;
    }

    private static void collectSubscriptions(Counted object, List<Subscription> held) {
        if (object instanceof Storage storage) {
            for (var index = 0; index < storage.shape().referenceColumns(); index++) {
                var column = storage.referenceColumn(index);
                for (var entry = 0; entry < storage.entryCount(); entry++) {
                    if (storage.isLive(entry) && column[entry] instanceof Subscription subscription) {
                        held.add(subscription);
                    }
                }
            }
        } else if (object instanceof FunctionValue value && !value.isScoped() && !value.isPopped()) {
            for (var index = 0; index < value.slot().layout().referenceCount(); index++) {
                if (value.referenceCapture(index) instanceof Subscription subscription) {
                    held.add(subscription);
                }
            }
        }
    }

    /// Checks the coroutines of `runtime` (milestone 10 design 3.3, 4.1): each one a root, a storage, a capture or
    /// a coroutine's slots or result reach, and each one the scheduler lists, has a handle in step with its frame,
    /// and, if it ended, keeps its frame only while it holds a result its owner can take: a frame without waiters,
    /// joined coroutine or slot arrays, which keeps result arrays only while it holds its result. An end whose own
    /// retry a second throwable cut short is pending until the repair at the next outermost host entry: nothing is
    /// checked then.
    static void checkEndedCoroutines(VmRuntime runtime) {
        if (runtime.entryState().countsDirty() && runtime.scheduler().endPending()) {
            return;
        }
        var violations = new ArrayList<String>();
        var pending = rootCoroutines(runtime);
        var seen = Collections.newSetFromMap(new IdentityHashMap<CoroutineHandle, Boolean>());
        while (!pending.isEmpty()) {
            var handle = pending.poll();
            if (seen.add(handle)) {
                checkHandle(handle, pending, violations);
            }
        }
        failOn(violations);
    }

    /// Checks `handle` and its frame, if it has one, and adds to `pending` the coroutines the frame references.
    private static void checkHandle(
            CoroutineHandle handle, ArrayDeque<CoroutineHandle> pending, List<String> violations) {
        var frame = handle.frame();
        if (frame == null) {
            if (!handle.done()) {
                violations.add(handle.resumeSlot().identity() + " lives without a frame");
            }
            return;
        }
        if (frame.handle() != handle || frame.done() != handle.done()) {
            violations.add(handle.resumeSlot().identity() + " has a handle out of step with its frame");
        }
        for (var value : frame.referencedValues()) {
            if (value instanceof CoroutineHandle other) {
                pending.add(other);
            } else if (value instanceof Counted counted) {
                collectCoroutines(counted, pending);
            }
        }
        var joined = frame.joined();
        if (joined != null) {
            pending.add(joined);
        }
        if (frame.done()) {
            checkEnded(frame, violations);
        }
    }

    /// Checks the coroutines and their per-module counts of `runtime` (milestone 10 design 3.3, 7.2): unless the
    /// counts are dirty, which the next outermost host entry's recount repairs and rebuilds, no end is pending, no
    /// start is on the stack of first runs, no listed coroutine is running, every one that waits for a join
    /// references the coroutine it joined, and each module index's count is the number of live coroutines the
    /// scheduler lists that it started.
    static void checkCoroutineCounts(VmRuntime runtime) {
        if (runtime.entryState().countsDirty()) {
            return;
        }
        var scheduler = runtime.scheduler();
        var violations = new ArrayList<String>();
        if (scheduler.endPending()) {
            violations.add("an end of a coroutine is pending between calls");
        }
        if (scheduler.firstRunDepth() != 0) {
            violations.add(scheduler.firstRunDepth() + " starts are on the stack of first runs between calls");
        }
        var live = new HashMap<Integer, Integer>();
        for (var frame : scheduler.liveCoroutines()) {
            live.merge(frame.startingModule(), 1, Integer::sum);
            var name = frame.resumeSlot().identity().toString();
            if (!frame.isSuspended()) {
                violations.add(name + " is running between calls");
            } else if (frame.waitKind() == CoroutineFrame.WAIT_JOIN && frame.joined() == null) {
                violations.add(name + " waits for a join to no coroutine");
            }
        }
        for (var index = 0; index <= runtime.faults().lastIndex(); index++) {
            var expected = live.getOrDefault(index, 0);
            if (scheduler.counts().count(index) != expected) {
                violations.add(
                        "the module of index " + index + " started " + expected + " live coroutines, but its count is "
                                + scheduler.counts().count(index));
            }
        }
        failOn(violations);
    }

    /// Returns whether `vm` is unusable.
    public static boolean failed(Vm vm) {
        return ApiAccess.factory().runtimeOf(vm).entryState().failed();
    }

    /// Returns the count of live coroutines the module `module` of `vm` started, as its scheduler keeps it.
    public static int coroutineCount(Vm vm, String module) {
        var runtime = ApiAccess.factory().runtimeOf(vm);
        var installed = Objects.requireNonNull(runtime.installedModuleOrNull(module), module);
        return runtime.scheduler().counts().count(installed.links().moduleIndex());
    }

    private static void checkEnded(CoroutineFrame frame, List<String> violations) {
        var name = frame.resumeSlot().identity() + " (ended)";
        if (!frame.holdsResult()) {
            violations.add(name + " keeps its frame without holding its result");
        }
        if (frame.holdsWaiterList()) {
            violations.add(name + " still lists waiters");
        }
        if (frame.joined() != null) {
            violations.add(name + " still references the coroutine it joined");
        }
        if (frame.slotArraysLength() != 0) {
            violations.add(name + " still has slot arrays");
        }
        if (frame.hasResultArrays() && !frame.holdsResult()) {
            violations.add(name + " has result arrays without holding its result");
        }
    }

    /// Returns the coroutines the scheduler of `runtime` lists, those its roots hold, and those its counted objects
    /// hold.
    private static ArrayDeque<CoroutineHandle> rootCoroutines(VmRuntime runtime) {
        var pending = new ArrayDeque<CoroutineHandle>();
        for (var frame : runtime.scheduler().liveCoroutines()) {
            pending.add(frame.handle());
        }
        for (var root : runtime.countRoots()) {
            if (root.value() instanceof CoroutineHandle handle) {
                pending.add(handle);
            }
        }
        for (var found : VmCounts.count(runtime.countRoots())) {
            collectCoroutines(found.object(), pending);
        }
        return pending;
    }

    private static void collectCoroutines(Counted object, ArrayDeque<CoroutineHandle> pending) {
        if (object instanceof Storage storage) {
            for (var index = 0; index < storage.shape().referenceColumns(); index++) {
                var column = storage.referenceColumn(index);
                for (var entry = 0; entry < storage.entryCount(); entry++) {
                    if (storage.isLive(entry) && column[entry] instanceof CoroutineHandle handle) {
                        pending.add(handle);
                    }
                }
            }
        } else if (object instanceof FunctionValue value && !value.isScoped() && !value.isPopped()) {
            for (var index = 0; index < value.slot().layout().referenceCount(); index++) {
                if (value.referenceCapture(index) instanceof CoroutineHandle handle) {
                    pending.add(handle);
                }
            }
        }
    }

    /// Checks `vm` from inside a call, as the class comment says.
    ///
    /// @throws AssertionError if an invariant does not hold
    public static void checkMidCall(Vm vm) {
        checkStateMidCall(stateOf(ApiAccess.factory().runtimeOf(vm)));
    }

    /// Returns, by module name, for each installed module of `vm` that exports one, the first, in name order, of its
    /// exported functions that take no argument and that the host can call: the limit sweep's call into each module
    /// after an injected trap (milestone 8 design 16.2).
    public static Map<String, String> probeFunctions(Vm vm) {
        var functions = new LinkedHashMap<String, String>();
        for (var module : ApiAccess.factory().runtimeOf(vm).modules()) {
            if (module.state() == InstalledModule.State.INSTALLED) {
                module.exportedFunctions().values().stream()
                        .filter(HostCalls.ExportedCall.Callable.class::isInstance)
                        .map(HostCalls.ExportedCall::function)
                        .filter(function -> function.parameterTypes().isEmpty())
                        .map(ExportedFunction::name)
                        .sorted()
                        .findFirst()
                        .ifPresent(name -> functions.put(module.name(), name));
            }
        }
        return functions;
    }

    /// Returns the slots of `vm`'s installations, those that Java may hold after a reload, for
    /// [#checkAfterReload(Vm, Slots)]: the values the modules made of their functions and handlers, and the
    /// slots of their lambdas. A reload keeps or retires each of them.
    public static Slots slotsOf(Vm vm) {
        return slotsOf(ApiAccess.factory().runtimeOf(vm));
    }

    /// Returns the slots of the installations of `runtime`, as [#slotsOf(Vm)] does.
    static Slots slotsOf(VmRuntime runtime) {
        var slots = new ArrayList<FunctionSlot>();
        for (var module : runtime.modules()) {
            collectSlots(module, slots);
        }
        return new Slots(slots);
    }

    private static void collectSlots(InstalledModule module, List<FunctionSlot> slots) {
        var links = module.links();
        var schema = module.schema();
        var identities = new ArrayList<FunctionIdentity>();
        schema.functions().forEach(function -> identities.add(function.identity()));
        schema.lambdas().forEach(lambda -> identities.add(lambda.identity()));
        schema.handlers().forEach(handler -> identities.add(handler.identity()));
        for (var identity : identities) {
            var value = links.existingValue(identity);
            if (value != null) {
                slots.add(value.slot());
            }
            var slot = links.lambdaSlots().get(identity);
            if (slot != null) {
                slots.add(slot);
            }
        }
    }

    /// Checks `vm` after a reload, as [#checkAfterReload(Vm, Slots)] does, with no slot from before it.
    ///
    /// @throws AssertionError if an invariant does not hold
    public static void checkAfterReload(Vm vm) {
        checkAfterReload(vm, new Slots(List.of()));
    }

    /// Checks `vm` after a reload (milestone 7 design 11.2): what [#check(Vm)] checks; each module's state
    /// schema against its installation ([StateSchemaAgreement]); that every live script and host call site of a
    /// module targets a method of its current module class, or traps; and that every live slot of a module,
    /// among `before`, those of its current installation and those of the values the VM's roots reach, has an
    /// identity its current state schema names and calls ([FunctionSlot#callee()]) a method of its current
    /// module class or a script call site of its current installation: no slot a reload keeps runs a replaced
    /// version's code; and that every definition a module owns is one its installed owner's interface publishes
    /// or replaces, live, a variable's cell the owner's cell, and the VM's value of its path linked and live
    /// (milestone 7 design 11.2).
    ///
    /// @param before the slots of the VM's installations before the reload ([#slotsOf(Vm)])
    /// @throws AssertionError if an invariant does not hold
    public static void checkAfterReload(Vm vm, Slots before) {
        check(vm);
        var runtime = ApiAccess.factory().runtimeOf(vm);
        var violations = new ArrayList<String>();
        var slots = new ArrayList<>(before.slots());
        for (var module : runtime.modules()) {
            StateSchemaAgreement.check(runtime, module.compiled());
            var lookup = FunctionConstants.moduleLookup(module.loader(), module.name());
            var sites =
                    new ArrayList<MutableCallSite>(module.links().callSites().values());
            for (var call : module.exportedFunctions().values()) {
                if (call instanceof HostCalls.ExportedCall.Callable callable) {
                    sites.add(callable.callSite());
                }
            }
            for (var site : sites) {
                checkTarget(lookup, site.getTarget(), module.name(), violations);
            }
            collectSlots(module, slots);
        }
        for (var found : VmCounts.count(runtime.countRoots())) {
            if (found.object() instanceof FunctionValue value) {
                slots.add(value.slot());
            }
        }
        for (var slot : slots) {
            checkSlot(runtime, slot, violations);
        }
        checkPublications(runtime, violations);
        failOn(violations);
    }

    /// Checks the definitions the modules of `runtime` own, as [#checkAfterReload(Vm, Slots)] says.
    private static void checkPublications(VmRuntime runtime, List<String> violations) {
        for (var entry : runtime.globals().moduleEntries()) {
            var path = entry.record().path();
            var owner = runtime.module(Objects.requireNonNull(entry.record().module(), path));
            var moduleInterface = owner == null ? null : owner.compiled().moduleInterface();
            if (owner == null || moduleInterface == null || moduleInterface.publication(path) == null) {
                violations.add("'" + path + "' is owned by module '"
                        + entry.record().module() + "', which is not installed or does not publish it");
                continue;
            }
            checkPublication(runtime, entry, owner, violations);
        }
    }

    /// Checks `entry`, the definition `owner` owns: live, a variable's cell the owner's, its path's value live.
    private static void checkPublication(
            VmRuntime runtime, GlobalEntry entry, InstalledModule owner, List<String> violations) {
        var path = entry.record().path();
        if (entry.retired()) {
            violations.add("'" + path + "' is defined, but retired");
        }
        // Cells have no value equality: equals is identity.
        if (entry.record().signature() instanceof Signature.PublishedSignature(ModuleExport.VariableExport variable)
                && !Layouts.isCompound(variable.type())
                && !Objects.equals(entry.cell(), owner.links().existingCell(path))) {
            violations.add("the cell of '" + path + "' is not the cell of module '" + owner.name() + "'");
        }
        var value = runtime.existingPathValue(path);
        if (value != null && (!value.slot().isLinked() || value.slot().isRetired())) {
            violations.add("the value of '" + path + "' is not linked, or retired");
        }
    }

    private static void checkTarget(
            MethodHandles.Lookup lookup, MethodHandle target, String moduleName, List<String> violations) {
        MethodHandleInfo info;
        try {
            info = lookup.revealDirect(target);
        } catch (IllegalArgumentException notDirect) {
            // A trap, which no direct handle is.
            return;
        }
        if (info.getDeclaringClass() != lookup.lookupClass()) {
            violations.add("a call site of module '" + moduleName + "' targets " + info + " of "
                    + info.getDeclaringClass().getClassLoader() + ", not the current module class");
        }
    }

    /// Checks `slot`, if it is a live slot of an installed module: its identity is in the module's current
    /// state schema, and it calls the module's current class or a script call site of its current installation.
    private static void checkSlot(VmRuntime runtime, FunctionSlot slot, List<String> violations) {
        var module = runtime.module(slot.identity().module());
        if (module == null || !slot.isLinked() || slot.isRetired() || slot.isPoisoned()) {
            return;
        }
        if (!identitiesOf(module.schema()).contains(slot.identity())) {
            violations.add("the slot of " + slot.displayText() + " has no function in its module");
        }
        var callee = slot.callee();
        if (callee instanceof MutableCallSite site) {
            if (!module.links().callSites().containsValue(site)) {
                violations.add("the slot of " + slot.displayText()
                        + " calls a script call site that is not its module's current one");
            }
            return;
        }
        var lookup = FunctionConstants.moduleLookup(module.loader(), module.name());
        try {
            var info = lookup.revealDirect((MethodHandle) Objects.requireNonNull(callee, "the callee"));
            if (info.getDeclaringClass() != lookup.lookupClass()) {
                violations.add("the slot of " + slot.displayText() + " calls " + info + " of "
                        + info.getDeclaringClass().getClassLoader() + ", not the current module class");
            }
        } catch (IllegalArgumentException notOfTheModuleClass) {
            // The lookup of the current module class cracks every direct handle of its methods: this one is of
            // another class, such as a replaced version's, or no direct handle.
            violations.add("the slot of " + slot.displayText() + " calls " + callee + ", no method of its module's"
                    + " current class");
        }
    }

    private static Set<FunctionIdentity> identitiesOf(ModuleStateSchema schema) {
        var identities = new HashSet<FunctionIdentity>();
        schema.functions().forEach(function -> identities.add(function.identity()));
        schema.lambdas().forEach(lambda -> identities.add(lambda.identity()));
        schema.handlers().forEach(handler -> identities.add(handler.identity()));
        return identities;
    }

    /// Returns the counted objects `vm`'s roots reach, each as its path from its root and its holders, in the
    /// order of the walk: two VMs in the same state give the same list.
    public static List<String> counts(Vm vm) {
        return VmCounts.count(stateOf(ApiAccess.factory().runtimeOf(vm)).roots()).stream()
                .map(found -> found.path() + " " + found.references())
                .toList();
    }

    /// Returns the bytes of `vm`'s state, as the round trip of a reload saves it (milestone 7 plan refinement 9): Java
    /// objects and subscriptions by their identity, so that any state has bytes, a state no codec saves included.
    /// Equal states give equal bytes: what a rolled-back transaction must leave (milestone 8 design 16.2 point 3).
    public static byte[] stateBytes(Vm vm) {
        return ApiAccess.factory().runtimeOf(vm).roundTrip(new IdentityTable());
    }

    /// Returns a description of `vm`'s scheduler of coroutines ([Scheduler#describe()]): its clock, tick and
    /// counts, and the state of each coroutine of its list, the cancelled waiters a save drops included.
    public static String schedulerState(Vm vm) {
        return ApiAccess.factory().runtimeOf(vm).scheduler().describe();
    }

    /// Returns the value of the reference variable `variable` of `vm`'s installed module `module`: a storage, a
    /// string, a function value or a coroutine; for tests that look at what a variable holds.
    ///
    /// @throws IllegalArgumentException if the module is not installed or the variable is not a reference cell
    public static @Nullable Object moduleVariable(Vm vm, String module, String variable) {
        var installed = ApiAccess.factory().runtimeOf(vm).installedModuleOrNull(module);
        if (installed == null || !(installed.links().cell(variable) instanceof ReferenceCell cell)) {
            throw new IllegalArgumentException("no reference variable " + module + "." + variable);
        }
        return cell.get();
    }

    /// Returns the number of `vm`'s live coroutines: running or suspended.
    public static int liveCoroutines(Vm vm) {
        return ApiAccess.factory().runtimeOf(vm).scheduler().liveCount();
    }

    /// Returns whether the counts of `vm` may be too high, until its next outermost host entry recounts them.
    public static boolean countsDirty(Vm vm) {
        return ApiAccess.factory().runtimeOf(vm).entryState().countsDirty();
    }

    /// Checks `state` as [#check(Vm)] checks a VM's.
    static void checkState(State state) {
        var violations = new ArrayList<String>();
        var pinStack = state.pinStack();
        if (pinStack.depth() != 0) {
            violations.add("the pin stack holds " + pinStack.depth() + " entries between host calls");
        }
        if (pinStack.arenaTop() != 0) {
            violations.add("the arena holds " + pinStack.arenaTop() + " scoped values between host calls");
        }
        var counted = VmCounts.count(state.roots());
        for (var found : counted) {
            checkHolders(found.object(), found.references(), state.countsDirty(), found::path, violations);
            if (found.object() instanceof Storage storage) {
                checkPinsAndLends(storage, found.permanentPins(), 0, found::path, violations);
            }
        }
        for (var empty : state.emptyStorages()) {
            var intact = empty.isImmortal() && empty.entryCount() == 0 && empty.holders() == Integer.MAX_VALUE;
            if (!intact || !empty.isEmptyConstant()) {
                violations.add("an empty storage of shape " + empty.shape().descriptor() + " is no longer the empty "
                        + "storage: length " + empty.entryCount() + ", holders " + empty.holders()
                        + ", empty constant " + empty.isEmptyConstant());
            }
        }
        for (var proxied : state.proxiedValues()) {
            checkFrozen(proxied, violations);
        }
        checkAcyclic(startsOf(counted, pinStack), pathsOf(counted), violations);
        failOn(violations);
    }

    /// Checks that `proxied`, the value behind a proxy that an installation constant caches (milestone 6 design
    /// 5.2), and every counted object it reaches are immortal: freezing shares nothing mortal with the VM.
    private static void checkFrozen(FunctionValue proxied, List<String> violations) {
        var name = "the proxied value of " + proxied.slot().displayText();
        for (var found : VmCounts.count(List.of(new VmCounts.Root(name, proxied, 0)))) {
            var immortal = switch (found.object()) {
                case Storage storage -> storage.isImmortal();
                case FunctionValue value -> value.isImmortal();
            };
            if (!immortal) {
                violations.add(found.path() + " is not immortal, though a proxy calls it");
            }
        }
    }

    /// Checks `state` as [#checkMidCall(Vm)] checks a VM's.
    static void checkStateMidCall(State state) {
        var violations = new ArrayList<String>();
        var counted = VmCounts.count(state.roots());
        var references = new LinkedHashMap<Counted, Integer>();
        var paths = pathsOf(counted);
        var pins = new HashMap<Counted, Integer>();
        for (var found : counted) {
            references.put(found.object(), found.references());
            pins.merge(found.object(), found.permanentPins(), Integer::sum);
        }
        var lends = new HashMap<Counted, Integer>();
        countPinStack(state.pinStack(), new PinStackCounts(references, pins, lends, paths), violations);
        for (var entry : references.entrySet()) {
            var object = entry.getKey();
            Supplier<String> path = paths.getOrDefault(object, () -> "?");
            checkHolders(object, entry.getValue(), true, path, violations);
            if (object instanceof Storage storage) {
                var expectedPins = pins.getOrDefault(storage, 0);
                checkPinsAndLends(storage, expectedPins, lends.getOrDefault(storage, 0), path, violations);
            }
        }
        checkAcyclic(List.copyOf(references.keySet()), paths, violations);
        failOn(violations);
    }

    /// Adds each entry of `pinStack` to `counts`: a counting protection as a reference, a loan and a pin to the
    /// storage's; and checks that the scoped entries hold scoped values, as many as the arena's top.
    private static void countPinStack(PinStack pinStack, PinStackCounts counts, List<String> violations) {
        var scopedEntries = 0;
        for (var index = 0; index < pinStack.depth(); index++) {
            var object = pinStack.entryAt(index);
            if (object == null) {
                continue;
            }
            var kind = pinStack.kindAt(index);
            switch (kind) {
                case PinStack.COUNTING -> counts.references().merge(object, 1, Integer::sum);
                case PinStack.LENDING -> counts.lends().merge(object, 1, Integer::sum);
                case PinStack.PINNING -> counts.pins().merge(object, 1, Integer::sum);
                case PinStack.SCOPED -> scopedEntries += checkScopedEntry(object, index, violations);
                default -> violations.add("entry " + index + " of the pin stack has the unknown kind " + kind);
            }
            if (kind != PinStack.SCOPED) {
                counts.references().putIfAbsent(object, 0);
                var kindName = object instanceof Storage ? "storage" : "function value";
                var path = "the " + kindName + " of entry " + index + " of the pin stack";
                counts.paths().putIfAbsent(object, () -> path);
            }
        }
        if (scopedEntries != pinStack.arenaTop()) {
            violations.add("the arena's top is " + pinStack.arenaTop() + ", but the pin stack holds " + scopedEntries
                    + " scoped entries");
        }
    }

    /// Checks that `object`, the object of the scoped entry `index` of the pin stack, is a scoped value;
    /// returns 1.
    private static int checkScopedEntry(Counted object, int index, List<String> violations) {
        if (!(object instanceof FunctionValue value) || !value.isScoped()) {
            violations.add("the scoped entry " + index + " of the pin stack holds no scoped value");
        }
        return 1;
    }

    /// Checks the holders of `object`, which `references` counted references hold: exactly, or at least that
    /// many if `atLeast`; [Integer#MAX_VALUE] if it is an immortal storage. A function value must be mortal or
    /// immortal: a scoped or popped one must not be reachable (design F11 rule 8).
    private static void checkHolders(
            Counted object, int references, boolean atLeast, Supplier<String> path, List<String> violations) {
        switch (object) {
            case Storage storage
            when storage.isImmortal() -> {
                if (storage.holders() != Integer.MAX_VALUE) {
                    violations.add(path.get() + ": immortal with holders " + storage.holders());
                }
            }
            case FunctionValue value when value.isImmortal() -> {
                // Its state is its holders: immortal values have exactly Integer.MAX_VALUE (F3).
            }
            case FunctionValue value
            when value.isScoped() -> violations.add(path.get() + ": a scoped function value is held outside the arena");
            case FunctionValue value
            when value.isPopped() -> violations.add(path.get() + ": a function value popped from the arena is held");
            default -> checkMortalHolders(object, references, atLeast, path, violations);
        }
    }

    private static void checkMortalHolders(
            Counted object, int references, boolean atLeast, Supplier<String> path, List<String> violations) {
        var wrong = atLeast ? object.holders() < references : object.holders() != references;
        if (wrong) {
            var expected = atLeast ? "at least " + references : String.valueOf(references);
            violations.add(path.get() + ": holders " + object.holders() + ", expected " + expected);
        }
    }

    private static void checkPinsAndLends(
            Storage storage, int pins, int lends, Supplier<String> path, List<String> violations) {
        if (storage.pins() != pins || storage.lends() != lends) {
            violations.add(path.get() + ": pins " + storage.pins() + " and lends " + storage.lends() + ", expected "
                    + pins + " and " + lends);
        }
    }

    /// Adds a violation for each counted object reachable from `starts` that reaches itself: a depth-first walk
    /// with an explicit stack, which finds an object on the path it is walking.
    private static void checkAcyclic(
            List<Counted> starts, Map<Counted, Supplier<String>> paths, List<String> violations) {
        // Looked up only, never iterated.
        var finished = new HashSet<Counted>();
        var onPath = new HashSet<Counted>();
        for (var start : starts) {
            if (!finished.contains(start)) {
                walkFrom(start, finished, onPath, paths, violations);
            }
        }
    }

    private static void walkFrom(
            Counted start,
            Set<Counted> finished,
            Set<Counted> onPath,
            Map<Counted, Supplier<String>> paths,
            List<String> violations) {
        var stack = new ArrayDeque<Visit>();
        stack.push(new Visit(start, childrenOf(start).iterator()));
        onPath.add(start);
        while (!stack.isEmpty()) {
            var visit = stack.peek();
            if (!visit.children().hasNext()) {
                stack.pop();
                onPath.remove(visit.object());
                finished.add(visit.object());
                continue;
            }
            var child = visit.children().next();
            if (onPath.contains(child)) {
                violations.add(
                        paths.getOrDefault(child, () -> "a counted object").get() + ": reaches itself");
            } else if (!finished.contains(child)) {
                stack.push(new Visit(child, childrenOf(child).iterator()));
                onPath.add(child);
            }
        }
    }

    /// Returns the counted objects `object` holds: those of the live entries of a storage's counted columns, or
    /// the counted captures of a function value neither scoped nor popped.
    private static List<Counted> childrenOf(Counted object) {
        var children = new ArrayList<Counted>();
        if (object instanceof Storage storage) {
            var shape = storage.shape();
            for (var index = 0; index < shape.countedColumnCount(); index++) {
                var column = storage.referenceColumn(shape.countedColumn(index));
                for (var entry = 0; entry < storage.entryCount(); entry++) {
                    if (storage.isLive(entry) && column[entry] instanceof Counted child) {
                        children.add(child);
                    }
                }
            }
        } else if (object instanceof FunctionValue value && !value.isScoped() && !value.isPopped()) {
            var layout = value.slot().layout();
            for (var index = 0; index < layout.countedReferenceCount(); index++) {
                if (value.referenceCapture(layout.countedReference(index)) instanceof Counted child) {
                    children.add(child);
                }
            }
        }
        return children;
    }

    private static List<Counted> startsOf(List<VmCounts.CountedObject> counted, PinStack pinStack) {
        var starts = new ArrayList<Counted>();
        for (var found : counted) {
            starts.add(found.object());
        }
        for (var index = 0; index < pinStack.depth(); index++) {
            var object = pinStack.entryAt(index);
            if (object != null) {
                starts.add(object);
            }
        }
        return starts;
    }

    /// Returns the paths of the `counted` objects, each computed only when a violation names it: computing one
    /// walks back to its root, so computing all of them would take a time quadratic in the depth of nested
    /// data.
    private static Map<Counted, Supplier<String>> pathsOf(List<VmCounts.CountedObject> counted) {
        // Looked up only, never iterated.
        var paths = new HashMap<Counted, Supplier<String>>();
        for (var found : counted) {
            paths.put(found.object(), found::path);
        }
        return paths;
    }

    private static void failOn(List<String> violations) {
        if (!violations.isEmpty()) {
            throw new AssertionError("the VM's counts are wrong:\n  " + String.join("\n  ", violations));
        }
    }

    /// Returns the state of `runtime` the checks read.
    static State stateOf(VmRuntime runtime) {
        var loaders = new ArrayList<ScriptClassLoader>(runtime.unitLoaders());
        loaders.addAll(runtime.snippets().cachedLoaders());
        var emptyStorages = new ArrayList<Storage>();
        var proxiedValues = new ArrayList<FunctionValue>();
        for (var loader : loaders) {
            for (var entry : loader.linkageTable()) {
                if (entry instanceof Storage storage && storage.isImmortal()) {
                    emptyStorages.add(storage);
                }
                var proxied = entry instanceof FunctionValue constant
                        ? constant.slot().proxiedValue()
                        : null;
                if (proxied != null) {
                    proxiedValues.add(proxied);
                }
            }
        }
        emptyStorages.addAll(runtime.loadedEmptyStorages());
        var entryState = runtime.entryState();
        return new State(
                runtime.countRoots(), entryState.pinStack(), entryState.countsDirty(), emptyStorages, proxiedValues);
    }

    /// What the checks read of a VM.
    ///
    /// @param roots the counted references outside counted objects
    /// @param pinStack the VM's pin stack, with its arena
    /// @param countsDirty whether the counts may be too high until the next host entry
    /// @param emptyStorages the empty storages of the installed units
    /// @param proxiedValues the values behind the proxies the installation constants of the installed units cache
    record State(
            List<VmCounts.Root> roots,
            PinStack pinStack,
            boolean countsDirty,
            List<Storage> emptyStorages,
            List<FunctionValue> proxiedValues) {

        State {
            roots = List.copyOf(roots);
            emptyStorages = List.copyOf(emptyStorages);
            proxiedValues = List.copyOf(proxiedValues);
        }
    }

    /// What the mid-call check counts per object: references from the roots and counting protections, pins
    /// (with the permanent ones), loans, and the path naming each object.
    private record PinStackCounts(
            Map<Counted, Integer> references,
            Map<Counted, Integer> pins,
            Map<Counted, Integer> lends,
            Map<Counted, Supplier<String>> paths) {}

    /// A counted object the walk of [#checkAcyclic] is in, and its children not yet walked.
    private record Visit(Counted object, Iterator<Counted> children) {}

    /// The slots of a VM's installations before a reload ([#slotsOf(Vm)]).
    ///
    /// @param slots the slots, in the order of the modules and of their state schemas
    public record Slots(List<FunctionSlot> slots) {

        public Slots {
            slots = List.copyOf(slots);
        }
    }
}
