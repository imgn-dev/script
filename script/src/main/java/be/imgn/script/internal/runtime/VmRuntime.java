package be.imgn.script.internal.runtime;

import be.imgn.script.ConsoleResult;
import be.imgn.script.Export;
import be.imgn.script.Inspection;
import be.imgn.script.Migration;
import be.imgn.script.Mismatch;
import be.imgn.script.PrintSink;
import be.imgn.script.ResourceLimits;
import be.imgn.script.Source;
import be.imgn.script.Timing;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.codegen.ModuleClassEmitter;
import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.compiler.LinkageRequest;
import be.imgn.script.internal.host.Exports;
import be.imgn.script.internal.host.HostForm;
import be.imgn.script.internal.host.HostForms;
import be.imgn.script.internal.runtime.InstalledModule.State;
import be.imgn.script.internal.runtime.support.CaptureLayout;
import be.imgn.script.internal.runtime.support.ColumnShape;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.CoroutineFrame;
import be.imgn.script.internal.runtime.support.CoroutineStarter;
import be.imgn.script.internal.runtime.support.DeterministicRandom;
import be.imgn.script.internal.runtime.support.DispatchStack;
import be.imgn.script.internal.runtime.support.EventSubscriber;
import be.imgn.script.internal.runtime.support.FunctionSlot;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.runtime.support.JavaAdapter;
import be.imgn.script.internal.runtime.support.MapStorage;
import be.imgn.script.internal.runtime.support.Meter;
import be.imgn.script.internal.runtime.support.ModuleIndex;
import be.imgn.script.internal.runtime.support.PinStack;
import be.imgn.script.internal.runtime.support.ReferenceCell;
import be.imgn.script.internal.runtime.support.ReturnRegisters;
import be.imgn.script.internal.runtime.support.RuntimeHooks;
import be.imgn.script.internal.runtime.support.Scheduler;
import be.imgn.script.internal.runtime.support.Storage;
import be.imgn.script.internal.runtime.support.StringCell;
import be.imgn.script.internal.runtime.support.Subscription;
import be.imgn.script.internal.runtime.support.VmServices;
import be.imgn.script.internal.save.CellScalars;
import be.imgn.script.internal.save.IdentityTable;
import be.imgn.script.internal.save.SaveDirectory;
import be.imgn.script.internal.save.SaveWriter;
import be.imgn.script.internal.save.SavedFunction;
import be.imgn.script.internal.semantics.ExpectedResult;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.vm.Cells;
import be.imgn.script.internal.vm.Dependency;
import be.imgn.script.internal.vm.EngineState;
import be.imgn.script.internal.vm.GlobalEntry;
import be.imgn.script.internal.vm.GlobalState;
import be.imgn.script.internal.vm.ModuleExport;
import be.imgn.script.internal.vm.ModuleStateSchema;
import be.imgn.script.internal.vm.Publication;
import be.imgn.script.internal.vm.Signature;
import be.imgn.script.internal.vm.Signature.CallableSignature;
import be.imgn.script.internal.vm.Signature.FunctionSignature;
import be.imgn.script.internal.vm.Signature.PublishedSignature;
import be.imgn.script.internal.vm.Signature.VariableSignature;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.CallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.MutableCallSite;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import java.util.function.DoubleConsumer;
import org.jspecify.annotations.Nullable;

/// The internal state of one VM: its engine's shared state, its services, its random generator, the state its host
/// entries keep (its return registers, its pin stack and whether its counts are dirty), its global definitions, the
/// modules installed in it with their class loaders, and its snippets.
///
/// `be.imgn.script.Vm` checks the host's arguments and delegates to it; the script test runner uses it directly
/// (through `ApiAccess.Factory.runtimeOf`), so that tests install modules through exactly the code a host uses.
///
/// Before the first VM is created, the runtime is warmed up ([WarmUp]), so that no class is first initialised
/// deep in a script's recursion (design 4).
public final class VmRuntime {

    /// The seed of a new VM's generator (design 8.2).
    private static final long DEFAULT_SEED = 0;

    /// The installation number of a unit that is no module's installation: a snippet's, which subscribes nothing
    /// (milestone 6 design 6.8).
    private static final long NO_INSTALLATION = 0;

    /// Why a VM is unusable once a throwable cut short the undoing of a failed installation.
    private static final String UNDOING_FAILED = "this VM failed to undo a failed installation; create a new VM";

    private final EngineState engineState;
    private final VmServices services;
    private final DeterministicRandom random;
    private final ReturnRegisters registers;
    private final HostEntryState entryState;

    /// The VM's meter, `null` in an unmetered VM (milestone 8 design MT1).
    private final @Nullable Meter meter;

    /// The limits of the calls into the VM (milestone 8 design MT4).
    private ResourceLimits limits = ResourceLimits.NONE;
    private final UnitDefiner unitDefiner;
    private final DependantRegistrar dependantRegistrar;
    private final Map<String, InstalledModule> modulesByName = new LinkedHashMap<>();
    private final GlobalState globals;
    private final VmSnippets snippets;
    private final GlobalBridgeCompiler globalBridges;
    private final HostArrayBindings hostArrays;
    private final VmEvents events;

    /// The VM's coroutines (milestone 10 design 3.2).
    private final Scheduler scheduler;

    /// The host entry through which [#advance(float)] ticks the scheduler, made the first time it is used or the VM
    /// is prepared.
    private @Nullable PreparedProxy<DoubleConsumer> advanceEntry;

    /// The resumer of the scheduler, which [#prepare()] prepares.
    private final PreparedProxy<Scheduler.Resumer> resumer;

    /// The VM's module indices, fault counts and disabled modules (milestone 8 design 11).
    private final ModuleFaults faults;

    /// How many installations of modules began in the VM: the sequence number of the last one, which orders its
    /// handlers among the others (milestone 6 design 9.5).
    private long installations;

    /// The VM's converter of function values to each host functional interface its units convert to (milestone 6
    /// design 5.2), by interface. Looked up only, never iterated.
    private final Map<Class<?>, JavaAdapter> javaAdapters = new HashMap<>();

    /// The VM's installation constant of each published function's path a unit took as a value, by path
    /// (milestone 6 design 2.1). Looked up only, never iterated.
    private final Map<String, FunctionValue> pathValues = new HashMap<>();

    /// The description of the function of each retired slot (milestone 6 design 2.5, milestone 7 design B5, 11.2),
    /// then of its enclosing functions, innermost first, kept when the slot was retired: VM state may still hold
    /// its values, which a save describes by it. Weak, so that a description goes with the last value of its
    /// slot; looked up only, never iterated.
    private final Map<FunctionSlot, List<SavedFunction>> retiredFunctions = new WeakHashMap<>();

    /// The VM-wide shape of each storage shape descriptor a restore asked for, by descriptor (milestone 7 design
    /// 4.2). Looked up only, never iterated.
    private final Map<String, ColumnShape> loadedShapes = new HashMap<>();

    /// The VM-wide immortal empty storage of each shape descriptor a restore asked for, an empty constant, by
    /// descriptor, in the order they were created (milestone 7 design 4.2, R2-m6).
    private final Map<String, Storage> loadedEmptyStorages = new LinkedHashMap<>();

    /// The shapes of the storages the host's values make (design 5.19), by descriptor.
    private final Map<String, ColumnShape> hostShapes = new HashMap<>();

    /// The builder of the forms the host's values take, made at its first use; `null` before.
    private @Nullable HostForms hostForms;

    /// Whether a restore is past its first phase: its modules, installing, link each other (milestone 7 design
    /// 10.1).
    private boolean restoring;

    /// The links of the modules a reload installs, by name, while it resolves their linkage (milestone 7 design
    /// 11.5 phase 1): units of the batch link the new versions of each other, not the installed ones. Looked up
    /// only.
    private @Nullable Map<String, ModuleLinks> reloadLinks;

    /// What the reload that runs does to the global definitions (milestone 7 design 11.2): from its first phase
    /// to its end, the units of its batch link the entries and values of the paths it retires or adds, and the
    /// values its round trip made, rather than the VM's current ones.
    private @Nullable ReloadPublications reloadPublications;

    /// The restored subscriptions a restore has not listed in their registries yet, in saved order: roots of the
    /// recount until it does (milestone 7 design 10.1 phases 2 and 3).
    private final Set<Subscription> pendingSubscriptions = new LinkedHashSet<>();

    /// Creates the runtime of a VM of the engine `engineState`, which times its modules and entry points if `timing`
    /// (milestone 9 design 4), and whose code makes traps as `trapSettings` says (design 5.6).
    public VmRuntime(EngineState engineState, PrintSink printSink, boolean timing, TrapSettings trapSettings) {
        this(
                engineState,
                printSink,
                timing,
                (compiled, linkageTable) -> ModuleInstaller.defineUnit(
                        compiled, linkageTable, engineState.javaClasses().reachableClasses(), trapSettings),
                GlobalState::addDependant);
    }

    /// Creates a runtime that defines units with `unitDefiner` and registers modules as dependants with
    /// `dependantRegistrar`; tests pass ones that fail. It does not time.
    VmRuntime(
            EngineState engineState,
            PrintSink printSink,
            UnitDefiner unitDefiner,
            DependantRegistrar dependantRegistrar) {
        this(engineState, printSink, false, unitDefiner, dependantRegistrar);
    }

    private VmRuntime(
            EngineState engineState,
            PrintSink printSink,
            boolean timing,
            UnitDefiner unitDefiner,
            DependantRegistrar dependantRegistrar) {
        WarmUp.ensureDone();
        this.engineState = engineState;
        this.services = new VmServices(printSink);
        this.random = new DeterministicRandom(DEFAULT_SEED);
        this.registers = new ReturnRegisters();
        // The arena of a VM whose code calls the borrow checker never reuses an object and poisons popped ones.
        var pinStack = new PinStack(engineState.compilerSettings().borrowChecks());
        if (engineState.compilerSettings().metered()) {
            MeteredWarmUp.ensureDone();
            this.meter = RuntimeHooks.newMeter();
        } else {
            this.meter = null;
        }
        this.hostArrays = new HostArrayBindings(engineState.definitions(), meter);
        var dispatches = new DispatchStack(meter, timing ? newTimer(meter) : null);
        this.faults = new ModuleFaults(dispatches, this::indexOfInstalled);
        this.entryState = new HostEntryState(
                registers, pinStack, this::countRoots, meter, dispatches, faults, this::recountCoroutines);
        entryState.findUnitsWith(this::positionsOfUnit);
        this.unitDefiner = unitDefiner;
        this.dependantRegistrar = dependantRegistrar;
        this.globals = new GlobalState(engineState.definitions());
        this.snippets = new VmSnippets(engineState, globals, entryState, this::defineUnit);
        this.globalBridges = new GlobalBridgeCompiler(engineState.javaClasses());
        this.events = new VmEvents(engineState, entryState, faults);
        this.resumer = newResumer();
        this.scheduler = new Scheduler(
                pinStack,
                registers,
                meter,
                dispatches,
                events,
                resumer.proxy(),
                engineState.definitions().ticksPerSecond());
    }

    /// Returns the timer of a VM of a timed engine (milestone 9 design 4.3), whose clock is the JVM's, unless a test
    /// gives another.
    private static Timer newTimer(@Nullable Meter meter) {
        TimedWarmUp.ensureDone();
        return new Timer(meter, RuntimeHooks.clock(System::nanoTime));
    }

    /// Returns the state this VM shares with the other VMs of its engine.
    public EngineState engineState() {
        return engineState;
    }

    /// Makes the bytes of each bridge unit of a global variable the VM compiles from now on go to `sink`, by unit
    /// name: for the digest of the classes the script test suite compiles (milestone 8 plan refinement 16).
    public void captureGlobalBridges(BiConsumer<String, byte[]> sink) {
        globalBridges.captureUnits(sink);
    }

    /// Returns the limits of the calls into the VM.
    public ResourceLimits limits() {
        return limits;
    }

    /// Sets the limits of the calls into the VM from the next call on (milestone 8 design MT5), which the caller
    /// checked its engine accepts.
    ///
    /// @throws IllegalStateException if the VM is unusable, or a transaction, a reload or a restore past its first
    ///     phase runs, which may roll the VM back (design TX2, AL7)
    /// @throws IllegalArgumentException if, in a metered VM, an installed module owns more subscriptions than
    ///     `newLimits` allow (AL7)
    public void setLimits(ResourceLimits newLimits) {
        entryState.requireLimitsUnlocked();
        if (meter != null) {
            requireSubscriptionsWithin(newLimits.maxSubscriptions());
            requireCoroutinesWithin(newLimits.maxCoroutines());
        }
        limits = newLimits;
        if (meter != null) {
            events.subscriptionCounts().setCap(newLimits.maxSubscriptions());
            scheduler.counts().setCap(newLimits.maxCoroutines());
            meter.setLimits(newLimits.executionBudget(), newLimits.callDepth(), newLimits.maxVmSize());
            meter.setAllocationLimits(
                    newLimits.allocationBudget(), newLimits.maxCollectionLength(), newLimits.maxStringLength());
        }
    }

    /// Checks that no installed module owns more than `cap` subscriptions (milestone 8 design AL7).
    ///
    /// @throws IllegalArgumentException naming the first module, in installation order, that does
    private void requireSubscriptionsWithin(int cap) {
        var counts = events.subscriptionCounts();
        for (var module : modulesByName.values()) {
            var count = counts.count(module.links().moduleIndex());
            if (count > cap) {
                throw new IllegalArgumentException("module '" + module.name() + "' owns " + count
                        + " subscriptions, more than maxSubscriptions " + cap);
            }
        }
    }

    /// Checks that no installed module started more live coroutines than `cap` (milestone 10 design 7.2).
    ///
    /// @throws IllegalArgumentException naming the first module, in installation order, that did
    private void requireCoroutinesWithin(int cap) {
        var counts = scheduler.counts();
        for (var module : modulesByName.values()) {
            var count = counts.count(module.links().moduleIndex());
            if (count > cap) {
                throw new IllegalArgumentException("module '" + module.name() + "' started " + count
                        + " live coroutines, more than maxCoroutines " + cap);
            }
        }
    }

    /// Does ahead of time the one-time work of the VM's host paths (design 5.20): the process's host warm-up, the
    /// first calls of the ticks' entry and of the scheduler's resumer, the linking of every instruction of the
    /// installed modules ([ScriptClassLoader#link()]), and the relinking of the snippet handles a redefinition left
    /// stale.
    ///
    /// @throws IllegalStateException if the VM is unusable
    public void prepare() {
        entryState.requireUsable();
        HostWarmUp.ensureDone();
        preparableAdvanceEntry().prepare();
        resumer.prepare();
        for (var module : modulesByName.values()) {
            module.loader().link();
        }
        snippets.prepare();
    }

    /// Advances the VM's clock by `seconds` and resumes the coroutines that are ready (milestone 10 design 3.2),
    /// through a host entry, the entry point `tick`: an outermost tick, or one a transaction's action makes
    /// directly, grants each module a share of the budget for the coroutines it started (design 7.1).
    ///
    /// @throws IllegalStateException if the VM is unusable or a tick runs
    /// @throws ScriptTrap the first trap a coroutine ended with, the later ones suppressed
    public void advance(float seconds) {
        entryState.requireUsable();
        if (scheduler.ticksPerSecond() > 0) {
            throw new IllegalStateException("this VM's clock counts " + scheduler.ticksPerSecond()
                    + " ticks per second: advance it with advanceTick() or advanceTicks(n), not by seconds");
        }
        if (scheduler.ticking()) {
            throw new IllegalStateException(Scheduler.TICK_REFUSAL);
        }
        // A proxy calls the handle without the engine's Java code catching Throwable, as HostCalls.call does.
        advanceEntry().accept(seconds);
    }

    /// Advances the VM's clock in ticks by `count` ticks, one tick at a time, each through the host entry of
    /// [#advance(float)] without moving the clock in seconds, so that each grants its shares as an outermost tick
    /// does; the first trap ends the call at the end of its tick, the later ticks not run.
    ///
    /// @throws IllegalStateException if the VM's clock counts seconds, the VM is unusable or a tick runs
    /// @throws ScriptTrap the first trap a coroutine ended with in the tick that trapped, the later ones suppressed
    public void advanceTicks(long count) {
        entryState.requireUsable();
        if (scheduler.ticksPerSecond() == 0) {
            throw new IllegalStateException("this VM's clock counts seconds: advance it with advance(seconds), or "
                    + "build its engine with ticksPerSecond(n) to count ticks");
        }
        if (scheduler.ticking()) {
            throw new IllegalStateException(Scheduler.TICK_REFUSAL);
        }
        var entry = advanceEntry();
        for (var tick = 0L; tick < count; tick++) {
            entry.accept(0);
        }
    }

    /// Returns the host entry of the ticks, made the first time it is used.
    private DoubleConsumer advanceEntry() {
        return preparableAdvanceEntry().proxy();
    }

    private PreparedProxy<DoubleConsumer> preparableAdvanceEntry() {
        var entry = advanceEntry;
        if (entry == null) {
            entry = newAdvanceEntry();
            advanceEntry = entry;
        }
        return entry;
    }

    /// Returns the host entry of [#advance(float)]: [#tick(Scheduler, double)] bound to the scheduler.
    private PreparedProxy<DoubleConsumer> newAdvanceEntry() {
        try {
            var tick = MethodHandles.lookup()
                    .findStatic(
                            VmRuntime.class, "tick", MethodType.methodType(void.class, Scheduler.class, double.class))
                    .bindTo(scheduler);
            return PreparedProxy.of(
                    DoubleConsumer.class,
                    DoubleConsumer.class.getMethod("accept", double.class),
                    HostEntry.wrapTick(tick, entryState));
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("the tick of the scheduler is not accessible", exception);
        }
    }

    /// Returns the resumer of the VM's scheduler: a proxy of the exact invoker of a resume slot's target, its
    /// function value `null`, which a resume method ignores.
    private static PreparedProxy<Scheduler.Resumer> newResumer() {
        var invoker =
                MethodHandles.exactInvoker(MethodType.methodType(int.class, FunctionValue.class, CoroutineFrame.class));
        var withoutValue = MethodHandles.insertArguments(invoker, 1, (Object) null);
        try {
            var resume = Scheduler.Resumer.class.getMethod("resume", MethodHandle.class, CoroutineFrame.class);
            return PreparedProxy.of(Scheduler.Resumer.class, resume, withoutValue);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("the resumer of the scheduler is not accessible", exception);
        }
    }

    /// Ticks `scheduler` by `seconds`, a `float` widened to cross the `DoubleConsumer` proxy. Package-private, not
    /// private, because only its method handle uses it.
    static void tick(Scheduler scheduler, double seconds) {
        scheduler.tick((float) seconds);
    }

    /// Returns the VM's scheduler of coroutines (milestone 10 design 3.2).
    public Scheduler scheduler() {
        return scheduler;
    }

    /// Returns the VM's meter, `null` in an unmetered VM.
    public @Nullable Meter meter() {
        return meter;
    }

    /// Returns the VM's global definitions and their state: the live scope compilations on the VM's thread resolve
    /// names against, snapshots, and the definitions the host makes.
    public GlobalState globals() {
        return globals;
    }

    /// Checks that the host may take a handle on the global variable of `entry` (milestone 7 plan amendment 144):
    /// during phase 3 of a restore, not on a variable a module published whose initialiser has not run, which an
    /// installation would not have published yet.
    ///
    /// @throws IllegalStateException if it may not
    public void requireInitialised(GlobalEntry entry) {
        PendingVariables.checkHostUse(entry);
    }

    /// Returns the VM's snippets: its snippet cache, and the handles and evaluations of snippets (design 6).
    public VmSnippets snippets() {
        return snippets;
    }

    /// Returns the VM's host arrays (milestone 5 design 6), created with the VM, one per host array of its engine.
    public HostArrayBindings hostArrays() {
        return hostArrays;
    }

    /// Returns a new provider of the slots, events, host variables, codecs and host arrays the decoding of a save
    /// binds through in this VM (milestone 7 plan refinement 3), which changes nothing in it.
    public RestoreSlots restoreSlots() {
        return new RestoreSlots(this);
    }

    /// Returns a new provider of the slots the round trip of a reload binds through (milestone 7 design 11.4):
    /// the modules of `installed`, those the reload keeps, by name, bind through their installed links.
    RestoreSlots reloadSlots(Map<String, InstalledModule> installed, ReloadPublications publications) {
        return new RestoreSlots(this, installed, publications);
    }

    /// Makes `publications` the view of the global definitions the reload that runs gives its batch, until
    /// [#endReload()].
    void beginReload(ReloadPublications publications) {
        reloadPublications = publications;
    }

    /// Ends the view [#beginReload] began.
    void endReload() {
        reloadPublications = null;
    }

    /// Reloads the modules `batch`, compiled for a reload, in dependency order, asking `migration` for every
    /// mismatch (milestone 7 design 11), and returns the mismatches resolved otherwise than by `fail`, and the
    /// slots it retired whose layout changed (plan refinement 2).
    ///
    /// @throws IllegalStateException if the VM's modules and definitions cannot change now, or a host entry runs;
    ///     if a mismatch is left unresolved ([be.imgn.script.StateMismatchException]) or a definition differs
    ///     ([be.imgn.script.DefinitionsChangedException]), the VM unchanged; if the rollback of a failure in phases
    ///     2 and 3 fails, the VM then unusable
    /// @throws be.imgn.script.ScriptTrap if a new initialiser traps, the reload rolled back (design 11.5)
    public List<Mismatch> reload(List<CompilationResult> batch, Migration migration) {
        entryState.requireDefinitionsUnlocked();
        entryState.requireBetweenCalls("a VM can be restored or reloaded only between calls into it");
        try (var _ = entryState.beginBatch()) {
            return new ReloadInstaller(this, entryState, batch, migration).reload();
        }
    }

    /// Returns where this VM's script state holds `null` where its type allows none, `null` if nowhere
    /// ([SaveWriter#firstNull(be.imgn.script.internal.save.VmStateView)]).
    @Nullable
    String firstNull() {
        return SaveWriter.firstNull(new VmSaveView(this, roots()));
    }

    /// Returns the save of this VM's script state in identity mode (milestone 7 design 11.4, plan refinement 9):
    /// Java objects and subscriptions written as their indices in `identities`.
    byte[] roundTrip(IdentityTable identities) {
        return SaveWriter.write(new VmSaveView(this, roots()), identities);
    }

    /// Defines and links the unit of `compiled`, a module of a reload, as the installation `installation`, its
    /// links `links`, the units of the batch linking each other's links `batchLinks` (milestone 7 design 11.5
    /// phase 1), without changing the VM's tables: its record stays out of them until the switch.
    RestoredModule defineReloaded(
            CompilationResult compiled, ModuleLinks links, long installation, Map<String, ModuleLinks> batchLinks) {
        reloadLinks = batchLinks;
        try {
            var moduleName = compiled.moduleName();
            var linkageTable = resolveLinkage(compiled.linkage(), links, installation);
            var loader = defineAndLink(compiled, linkageTable, links);
            var module = InstalledModule.installing(
                    moduleName,
                    loader,
                    HostCalls.exportedCalls(
                            loader, moduleName, compiled.exportedFunctions(), engineState.javaClasses()),
                    links,
                    Objects.requireNonNull(compiled.stateSchema(), "stateSchema"),
                    installation,
                    compiled);
            return new RestoredModule(compiled, module, linkageTable);
        } finally {
            reloadLinks = null;
        }
    }

    /// Returns the number of the last installation.
    long lastInstallation() {
        return installations;
    }

    /// Makes `last` the number of the last installation: a reload's additions took the numbers up to it.
    void setLastInstallation(long last) {
        installations = last;
    }

    /// Puts `module`, a reload's new version of a module or an addition, in the VM's table: in the place of the
    /// version it replaces, or last. The console's snippets that link the version it replaces are
    /// dropped (milestone 9 design 5.2).
    void putModule(InstalledModule module) {
        snippets.purgeModule(module.name());
        modulesByName.put(module.name(), module);
    }

    /// Registers the module `moduleName`, which a reload installs, as a dependant of each of `dependencies`.
    void registerDependant(String moduleName, List<Dependency> dependencies) {
        dependantRegistrar.register(globals, moduleName, dependencies);
    }

    /// Returns the VM's value of the global path `path` if a unit or a restore made one, else `null`.
    @Nullable
    FunctionValue existingPathValue(String path) {
        return pathValues.get(path);
    }

    /// Makes the values of `values`, by path, the VM's values of their paths: those a reload's round trip made.
    void addPathValues(Map<String, FunctionValue> values) {
        pathValues.putAll(values);
    }

    /// Forgets the VM's value of the path `path`, which a reload retired.
    void removePathValue(String path) {
        pathValues.remove(path);
    }

    /// Returns a copy of the VM's values of global paths, by path, which a reload's journal records (milestone 7
    /// design 11.5); looked up only.
    Map<String, FunctionValue> pathValuesCopy() {
        return new HashMap<>(pathValues);
    }

    /// Makes `former`, what [#pathValuesCopy()] returned, the VM's values of global paths again: the rollback of
    /// a reload.
    void reinstatePathValues(Map<String, FunctionValue> former) {
        pathValues.clear();
        pathValues.putAll(former);
    }

    /// Takes the module `moduleName`, a reload's addition, out of the VM's table: the rollback of the reload. The
    /// console's snippets that link it are dropped.
    void removeModule(String moduleName) {
        snippets.purgeModule(moduleName);
        modulesByName.remove(moduleName);
    }

    /// Returns the VM's module indices, fault counts and disabled modules (milestone 8 design 11).
    ModuleFaults faults() {
        return faults;
    }

    /// Returns the index a reload or a restore gives its module `moduleName` (milestone 8 plan refinement 17): the
    /// installed module's, which a reload replaces, or a fresh one.
    int indexForReloadOrRestore(String moduleName) {
        var index = indexOfInstalled(moduleName);
        return index != ModuleIndex.NONE ? index : faults.newIndex(moduleName);
    }

    /// Returns the fault count of the installed module `moduleName` (milestone 8 design FI2).
    ///
    /// @throws IllegalArgumentException if no module of that name is installed
    public long faultCount(String moduleName) {
        return faults.faultCount(installedIndex(moduleName));
    }

    /// Disables the installed module `moduleName` (milestone 8 design FI3): every way into its code traps with
    /// `module disabled`, and the dispatcher skips its handlers. Does nothing if it is disabled.
    ///
    /// @throws IllegalArgumentException if no module of that name is installed
    public void disableModule(String moduleName) {
        var module = installedModule(moduleName);
        var entries = new ArrayList<GlobalEntry>();
        for (var entry : globals.moduleEntries()) {
            if (moduleName.equals(entry.record().module())) {
                entries.add(entry);
            }
        }
        faults.disable(module, entries);
    }

    /// Enables the installed module `moduleName` (milestone 8 design FI3). Does nothing if it is enabled.
    ///
    /// @throws IllegalArgumentException if no module of that name is installed
    public void enableModule(String moduleName) {
        faults.enable(installedModule(moduleName));
    }

    /// Cancels every live coroutine the installed module `moduleName` started or whose function it defines
    /// (milestone 10 design 7.3), and returns how many it cancelled.
    ///
    /// @throws IllegalArgumentException if no module of that name is installed
    /// @throws IllegalStateException if the VM is unusable, or a reload's journal is open
    public int cancelCoroutines(String moduleName) {
        entryState.requireUsable();
        return scheduler.cancelOfModule(installedIndex(moduleName));
    }

    /// Returns whether the installed module `moduleName` is enabled (milestone 8 design FI3).
    ///
    /// @throws IllegalArgumentException if no module of that name is installed
    public boolean isModuleEnabled(String moduleName) {
        return !faults.isDisabled(installedIndex(moduleName));
    }

    /// Runs the snippet `text` in the scope of the installed module `moduleName` as a console line (milestone 9
    /// design 5.1), and returns the static type and the inspection text of its result.
    ///
    /// @throws IllegalArgumentException if no module of that name is installed
    /// @throws be.imgn.script.CompilationException if the snippet has compile errors
    /// @throws be.imgn.script.ScriptTrap if the snippet traps
    public ConsoleResult console(String moduleName, String text) {
        return snippets.console(installedModule(moduleName), text);
    }

    /// Runs the snippet `text` with no stated type in the scope of the installed module `moduleName` (milestone 9
    /// design 5.1), and returns its result, boxed, or `null` without a value.
    ///
    /// @throws IllegalArgumentException if no module of that name is installed
    /// @throws be.imgn.script.CompilationException if the snippet has compile errors
    /// @throws be.imgn.script.ScriptTrap if the snippet traps
    public @Nullable Object evaluateInModule(String moduleName, String text) {
        return snippets.evaluateInModule(installedModule(moduleName), text);
    }

    /// Compiles the snippet `source`, which must produce `expected`, in the scope of the installed module
    /// `moduleName`, without the caches; for the script test suite, which compiles snippets with its own source
    /// names, as [VmSnippets#run(CompilationResult)].
    ///
    /// @throws IllegalArgumentException if no module of that name is installed
    public CompilationResult compileInModule(String moduleName, Source source, ExpectedResult expected) {
        return snippets.compileInModule(installedModule(moduleName), source, expected);
    }

    /// Installs `compiled`, a snippet [#compileInModule] compiled without errors in the scope of the installed module
    /// `moduleName`, without the caches, runs it, and returns its result, boxed, or `null` without a value; for the
    /// script test suite.
    ///
    /// @throws IllegalArgumentException if no module of that name is installed
    /// @throws be.imgn.script.ScriptTrap if the snippet traps
    public @Nullable Object runInModule(String moduleName, CompilationResult compiled) {
        return snippets.runInModule(installedModule(moduleName), compiled);
    }

    private int installedIndex(String moduleName) {
        return installedModule(moduleName).links().moduleIndex();
    }

    private InstalledModule installedModule(String moduleName) {
        var module = modulesByName.get(moduleName);
        if (module == null || module.state() != State.INSTALLED) {
            throw new IllegalArgumentException("no module named '" + moduleName + "' is installed");
        }
        return module;
    }

    /// Returns the VM's events (milestone 6 design 9): its registries, its raises and its trap policy.
    public VmEvents events() {
        return events;
    }

    /// Returns the VM's random generator, which scripts and the host's `VmRandom` share (design 8.3).
    public DeterministicRandom random() {
        return random;
    }

    /// Returns the VM's return registers, through which its script functions return compound values (milestone 4
    /// design 7.4).
    public ReturnRegisters registers() {
        return registers;
    }

    /// Defines a global variable of signature `signature`, or redefines one, and sets its value to `initialValue`,
    /// a value of its type checked by the caller (design 4.1). A variable of a struct type gets the bridge unit
    /// through which the host reads and writes it (milestone 4 design 8.3), and its initial value is written
    /// through it, so an exception of the record's code leaves the old definition, if any, in place.
    ///
    /// @return the entry of the variable
    /// @throws IllegalStateException if the redefinition is not allowed
    public GlobalEntry defineVariable(String path, VariableSignature signature, @Nullable Object initialValue) {
        var before = hostVariablesBytes();
        GlobalEntry entry;
        if (signature.record() == null) {
            entry = globals.defineVariable(path, signature.type(), signature.readOnly(), initialValue);
        } else {
            entry = globals.defineStructVariable(
                    path, signature, Objects.requireNonNull(initialValue, "initialValue"), globalBridges);
        }
        adjustSize(hostVariablesBytes() - before);
        return entry;
    }

    /// Returns the bytes of the cells of the writable host variables in the VM's size (milestone 8 design VS1),
    /// 0 in an unmetered VM, which keeps no size.
    private long hostVariablesBytes() {
        var bytes = 0L;
        if (meter != null) {
            for (var entry : globals.writableHostVariables()) {
                bytes += hostVariableBytes(entry);
            }
        }
        return bytes;
    }

    /// Returns whether `entry` is a writable host variable's, as [GlobalState#writableHostVariables()] lists them.
    private static boolean isWritableHostVariable(GlobalEntry entry) {
        var record = entry.record();
        return record.module() == null
                && !entry.retired()
                && record.signature() instanceof VariableSignature variable
                && !variable.readOnly();
    }

    /// Returns the bytes of the cells of the host variable `entry` in the VM's size (milestone 8 design VS1): 0
    /// unless it is a writable host variable of a metered VM, whose cells are roots of the state.
    public long hostVariableBytes(GlobalEntry entry) {
        var bytes = 0L;
        if (meter != null && isWritableHostVariable(entry)) {
            for (var cell : VmRoots.cellsOfHostVariable(entry)) {
                bytes += Meter.cellBytes(cell);
            }
        }
        return bytes;
    }

    /// Defines a host function of signature `signature`, which the caller computed from `implementation`'s type with
    /// [HostFunctions#signatureOf], or redefines one (design 3.3, 4.1).
    ///
    /// @throws IllegalStateException if the redefinition is not allowed
    public void defineFunction(String path, FunctionSignature signature, MethodHandle implementation) {
        globals.defineFunction(path, signature, HostFunctions.prepare(implementation));
    }

    /// Checks that no module named `moduleName` is installed or being installed.
    ///
    /// @throws IllegalStateException if the name is taken
    public void requireNameIsFree(String moduleName) {
        var module = modulesByName.get(moduleName);
        if (module != null) {
            var reason = module.state() == State.INSTALLED ? " is already loaded" : " is being installed";
            throw new IllegalStateException("a module named '" + moduleName + "'" + reason);
        }
    }

    /// Installs a compiled module and runs its initialiser (design 2.5). Installation is all or nothing
    /// (`docs/design/05-02-generated-code-and-vm-state.md` 5.2): the module counts as installed only once its
    /// initialiser has returned, so after a trap, or any other throwable, the same name can be installed again.
    /// Its interface is added to the VM's definitions then, for importers to compile against (milestone 6
    /// design 6.4).
    ///
    /// @throws IllegalStateException if a module of the same name is installed or being installed
    /// @throws be.imgn.script.DefinitionsChangedException if a global definition the module depends on changed
    ///     since it was compiled (design 7.3), a module it imports or links is not installed, or a
    ///     definition of another module it uses changed its interface fingerprint (milestone 6 design 6.5)
    /// @throws be.imgn.script.ScriptTrap if the initialiser traps
    public void install(CompilationResult compiled) {
        try (var _ = entryState.beginBatch()) {
            installOne(compiled);
        }
    }

    /// Installs the modules `batch`, in order, as [#install(CompilationResult)] does each, and delivers the changes of
    /// watched values once, at the end (milestone 9 design 3.2).
    ///
    /// @throws IllegalStateException if a module of the same name as one of them is installed or being installed
    /// @throws be.imgn.script.DefinitionsChangedException as [#install(CompilationResult)] throws it
    /// @throws be.imgn.script.ScriptTrap if an initialiser traps, the modules before it installed
    public void installAll(List<CompilationResult> batch) {
        try (var _ = entryState.beginBatch()) {
            for (var compiled : batch) {
                installOne(compiled);
            }
        }
    }

    private void installOne(CompilationResult compiled) {
        entryState.requireDefinitionsUnlocked();
        if (compiled.hasErrors()) {
            throw new IllegalArgumentException("cannot install a module that has errors: " + compiled.moduleName());
        }
        var moduleInterface = Objects.requireNonNull(compiled.moduleInterface(), "moduleInterface");
        var schema = Objects.requireNonNull(compiled.stateSchema(), "stateSchema");
        var moduleName = compiled.moduleName();
        requireNameIsFree(moduleName);
        globals.validateInterfaces(compiled.linkedModules(), compiled.interfaceUses());
        var dependencies = compiled.dependencies();
        globals.validate(dependencies, "module");
        var publications = compiled.publications();
        globals.validatePublications(moduleName, publications);
        globals.validatePublicationUses(compiled.publicationUses());
        // Creating the cells, defining the unit and creating the call sites of its exported functions run no script or
        // host code and change no VM state, so if they fail (a JVM error, such as a stack overflow when a host function
        // loads a module deep in a recursion), there is nothing to undo.
        // The installation's number is taken before its linkage is resolved: its event subscribers name it as the
        // owner of the subscriptions its code makes.
        installations++;
        var installation = installations;
        var links = new ModuleLinks(moduleName, meter, faults.newIndex(moduleName));
        var linkageTable = resolveLinkage(compiled.linkage(), links, installation);
        var loader = defineAndLink(compiled, linkageTable, links);
        var module = InstalledModule.installing(
                moduleName,
                loader,
                HostCalls.exportedCalls(loader, moduleName, compiled.exportedFunctions(), engineState.javaClasses()),
                links,
                schema,
                installation,
                compiled);
        // Reserving the name and registering as a dependant before the initialiser runs keep code it calls from
        // installing a module of that name, and from redefining a global the module uses incompatibly. They run inside
        // the `try`, since a stack overflow can hit them too; the name was free and no code has run since, so any
        // entry of that name, and any registration of the module, is this installation's to undo.
        var installed = false;
        try {
            modulesByName.put(moduleName, module);
            adjustSize(cellBytes(module));
            dependantRegistrar.register(globals, moduleName, dependencies);
            globals.reservePublications(moduleName, publications);
            HostEntry.runInitializer(loader, moduleName, entryState);
            registerHandlers(moduleName, links.moduleIndex(), installation, compiled.linkage(), linkageTable);
            modulesByName.put(moduleName, module.withState(State.INSTALLED));
            // The paths are defined once the initialiser has returned, so that no code reaches them before the
            // module's variables hold their values (design 7.2).
            globals.publish(moduleInterface, publications, new InstalledPublications(module));
            // Importers may compile against the module only once it is installed, never while its initialiser runs.
            // Last, so that nothing can fail after it: a failed installation never leaves its interface behind.
            globals.addModuleInterface(moduleInterface);
            installed = true;
        } finally {
            if (!installed) {
                undoInstallation(module, compiled, linkageTable, installation);
            }
        }
    }

    /// Undoes the installation of `module`, numbered `installation`, which `compiled` defined with the linkage
    /// `linkageTable`, after its initialiser or a later step failed. A throwable that cuts the undoing short leaves
    /// a half-installed module, its subscriptions or coroutines possibly live: the VM is unusable then, as after a
    /// failed rollback.
    private void undoInstallation(
            InstalledModule module, CompilationResult compiled, List<Object> linkageTable, long installation) {
        var moduleName = module.name();
        var undone = false;
        try {
            // The slots go before the name, so that no installation of the same name can exist while a value of
            // this one still calls its code.
            var slots = FunctionConstants.slotsOf(moduleName, compiled.linkage(), linkageTable);
            events.cancelInstallation(installation, slots);
            scheduler.cancelInstallation(slots, module.links().moduleIndex());
            FunctionConstants.retire(moduleName, compiled.linkage(), linkageTable);
            keepRetired(slots, Objects.requireNonNull(compiled.stateSchema(), "stateSchema"));
            adjustSize(-cellBytes(module));
            releaseCells(VmRoots.cellsOf(module));
            globals.removeDependant(moduleName, compiled.dependencies());
            globals.releasePublications(moduleName);
            modulesByName.remove(moduleName);
            snippets.purgeModule(moduleName);
            if (meter != null && entryState.nesting() == 0) {
                // What the initialiser's trap left unreleased is garbage now, which only a walk leaves out
                // (milestone 8 design VS2); a failure during a call keeps the size until the next recount.
                entryState.settle();
            }
            undone = true;
        } finally {
            if (!undone) {
                entryState.markFailed(UNDOING_FAILED);
            }
        }
    }

    /// Returns the bytes of the cells of `module` in the VM's size (milestone 8 design VS1), their strings
    /// included.
    private static long cellBytes(InstalledModule module) {
        var bytes = 0L;
        for (var cell : module.cells()) {
            bytes += Meter.cellBytes(cell);
        }
        return bytes;
    }

    /// Changes the VM's size by `bytes` without a check, in a metered VM: a change the host made (milestone 8
    /// design VS2). An installation adds its cells when they are created and takes them back if it fails, since it
    /// may run during a call, whose temporaries no walk sees; between calls, a failed one then sets the size by the
    /// walk.
    public void adjustSize(long bytes) {
        if (meter != null) {
            meter.adjust(bytes);
        }
    }

    /// Returns the VM's size (milestone 8 design 7): the bytes of its live script data, accounted in a metered VM,
    /// computed by a walk of its state otherwise.
    public long size() {
        return entryState.size();
    }

    /// Registers the declared handlers among `requests`, whose resolved entries `linkageTable` holds, of the
    /// installation `installation` of the module `moduleName`, once its initialiser has returned (milestone 6
    /// design 9.2): each in its event's registry, in declaration order, after the handlers of the installations
    /// that began before it.
    private void registerHandlers(
            String moduleName,
            int moduleIndex,
            long installation,
            List<LinkageRequest> requests,
            List<Object> linkageTable) {
        var sequence = 0;
        for (var index = 0; index < requests.size(); index++) {
            if (requests.get(index) instanceof LinkageRequest.DeclaredHandler handler) {
                var value = (FunctionValue) linkageTable.get(index);
                events.register(handler.eventPath(), value, moduleName, moduleIndex, installation, sequence);
                sequence++;
            }
        }
    }

    /// Releases each counted reference that `cells`, those of an installation that failed, hold, and empties
    /// them (design 2.5 rule 2), so that a value the initialiser also stored elsewhere, in another module's
    /// variable for one, keeps exactly that holder. Counts that are dirty are left to the next recount, whose
    /// roots no longer include the cells.
    private void releaseCells(List<VmRoots.NamedCell> cells) {
        if (entryState.countsDirty()) {
            return;
        }
        for (var namedCell : cells) {
            if (namedCell.cell() instanceof ReferenceCell cell) {
                releaseCounted(cell.get());
                cell.set(null);
            }
        }
    }

    /// Empties `cells`, those of a console snippet's hidden result (milestone 9 design 5.2), which are no roots of
    /// the VM's state: releases the counted reference each holds, unless the counts are dirty, which the next
    /// recount, which does not see the cells, settles; and in a metered VM, takes back from its size what storing
    /// their values added (milestone 8 design VS2), a string's or a frozen copy's bytes.
    static void emptyCells(List<Object> cells, HostEntryState entryState) {
        var meter = entryState.meter();
        var countsDirty = entryState.countsDirty();
        for (var cell : cells) {
            switch (cell) {
                case StringCell text -> {
                    if (meter != null) {
                        meter.adjust(Meter.stringBytes("") - Meter.stringBytes(text.get()));
                    }
                    // The value of a new cell.
                    text.set("");
                }
                case ReferenceCell reference -> {
                    if (meter != null) {
                        meter.adjust(-Meter.referenceBytes(reference.get()));
                    }
                    if (!countsDirty) {
                        releaseCounted(reference.get());
                    }
                    reference.set(null);
                }
                default -> {
                    // A scalar's cell holds no reference.
                }
            }
        }
    }

    /// Releases `value` if it is a counted reference: a storage or a function value.
    private static void releaseCounted(@Nullable Object value) {
        switch (value) {
            case ColumnStorage storage -> ColumnStorage.release(storage);
            case MapStorage storage -> MapStorage.release(storage);
            case FunctionValue function -> FunctionValue.release(function);
            case null, default -> {
                // Not a counted reference.
            }
        }
    }

    /// Restores `bytes`, a save [be.imgn.script.SavedVm#parse(byte[])] accepted, of the modules `savedModules`,
    /// into this VM with `modules`, the restoring modules in list order, asking `migration` for every mismatch
    /// (milestone 7 design 10), and returns the mismatches resolved otherwise than by `fail` (9.6).
    ///
    /// @throws IllegalStateException if the VM's modules and definitions cannot change now, a host entry runs, or
    ///     a module was ever installed in the VM; if a mismatch is left unresolved
    ///     ([be.imgn.script.StateMismatchException]) or a definition the modules use differs
    ///     ([be.imgn.script.DefinitionsChangedException]), the VM unchanged; if phases 2 to 4 fail, the VM then
    ///     unusable
    /// @throws be.imgn.script.InvalidSaveException if the save holds what this engine refuses (plan refinement 4),
    ///     or holds the generator's state while this engine has no built-in generator, or the other way round
    /// @throws be.imgn.script.ScriptTrap if a new initialiser traps, the VM then unusable
    public List<Mismatch> restore(
            byte[] bytes, SaveDirectory directory, List<CompilationResult> modules, Migration migration) {
        entryState.requireDefinitionsUnlocked();
        entryState.requireBetweenCalls("a VM can be restored or reloaded only between calls into it");
        if (installations != 0) {
            throw new IllegalStateException("restore needs a VM in which no module was ever installed");
        }
        requireGeneratorAgrees(directory);
        requireClockAgrees(directory);
        var savedModules = directory.moduleNames();
        try (var _ = entryState.beginBatch()) {
            return new StateRestorer(this, entryState, bytes, savedModules, modules, migration).restore();
        }
    }

    /// Checks that a save whose directory is `directory` holds the generator's state exactly when this engine has
    /// the built-in generator (design 5.13.9): a state is never dropped, and a generator never seeded silently.
    ///
    /// @throws be.imgn.script.InvalidSaveException if it does not
    private void requireGeneratorAgrees(SaveDirectory directory) {
        var builtInRandom = engineState.definitions().builtInRandom();
        if (directory.holdsGenerator() == builtInRandom) {
            return;
        }
        var offset = directory.generatorOffset();
        var cause = builtInRandom
                ? "the save holds no state of the built-in random generator, since the engine that wrote it had none, "
                        + "but this engine has the built-in generator; restore it into a VM of an engine built with "
                        + "builtInRandom(false)"
                : "the save holds the state of the built-in random generator, but this engine has none; restore it "
                        + "into a VM of an engine with the built-in generator";
        throw ApiAccess.factory()
                .newInvalidSaveException(offset, "invalid save at byte " + offset + " (GENERATOR): " + cause);
    }

    /// Checks that a save whose directory is `directory` has a clock of the kind of this engine's: in ticks, at the
    /// same rate, or in seconds (design 5.13.9), so that no deadline is ever converted.
    ///
    /// @throws be.imgn.script.InvalidSaveException if it does not
    private void requireClockAgrees(SaveDirectory directory) {
        var engineRate = engineState.definitions().ticksPerSecond();
        var savedRate = directory.ticksPerSecond();
        if (savedRate == engineRate) {
            return;
        }
        var saved = savedRate == 0 ? "a clock in seconds" : "a clock of " + savedRate + " ticks per second";
        var engine = engineRate == 0
                ? "this engine's clock counts seconds"
                : "this engine's clock counts " + engineRate + " ticks per second";
        var offset = directory.clockOffset();
        throw ApiAccess.factory()
                .newInvalidSaveException(
                        offset,
                        "invalid save at byte " + offset + " (COROUTINES): the save holds " + saved + ", but " + engine
                                + "; restore it into a VM of an engine with the same clock");
    }

    /// Checks that the VM's modules and definitions may change: that it is usable and no restore is past its first
    /// phase (milestone 7 design 3.2, SP3).
    ///
    /// @throws IllegalStateException if they may not
    public void requireDefinitionsUnlocked() {
        entryState.requireDefinitionsUnlocked();
    }

    /// Returns the VM-wide shape of the storages whose shape descriptor is `descriptor`, created the first time
    /// (milestone 7 design 4.2).
    ColumnShape loadedShape(String descriptor) {
        return loadedShapes.computeIfAbsent(descriptor, this::newShape);
    }

    /// Returns the VM-wide immortal empty storage of the shape descriptor `descriptor`, an empty constant, created
    /// the first time (milestone 7 design 4.2, R2-m6): a map's if the descriptor is a map's, a list's otherwise.
    Storage loadedEmptyStorage(String descriptor) {
        var empty = loadedEmptyStorages.get(descriptor);
        if (empty == null) {
            var shape = loadedShape(descriptor);
            empty = shape.isMap() ? MapStorage.createEmpty(shape) : ColumnStorage.createEmpty(shape);
            loadedEmptyStorages.put(descriptor, empty);
        }
        return empty;
    }

    /// Returns the VM-wide empty storages a restore created, in the order it created them; for the checks of
    /// tests.
    List<Storage> loadedEmptyStorages() {
        return List.copyOf(loadedEmptyStorages.values());
    }

    /// Begins the second phase of a restore (milestone 7 design 10.1): the modules installing link each other, and
    /// the VM's value of each path in `restoredPathValues`, which the restore made unlinked, is the one units
    /// that take the path as a value get.
    void beginRestore(Map<String, FunctionValue> restoredPathValues) {
        restoring = true;
        pathValues.putAll(restoredPathValues);
    }

    /// Installs `compiled` as the installation `installation`, its links `links`, without running its
    /// initialiser (milestone 7 design 10.1 phase 2): defines its unit, links it, creates its cells, registers it
    /// as a dependant, and defines its new paths, its interface joining the definitions with them, so that a
    /// snippet compiled in phase 3 finds the fingerprint of each publication it uses (plan amendment 145);
    /// [#replaceRestored] makes its replacements once every module is attached. It stays installing until the
    /// restore initialises it.
    RestoredModule attachRestored(CompilationResult compiled, ModuleLinks links, long installation) {
        var moduleName = compiled.moduleName();
        var linkageTable = resolveLinkage(compiled.linkage(), links, installation);
        var loader = defineAndLink(compiled, linkageTable, links);
        var module = InstalledModule.installing(
                moduleName,
                loader,
                HostCalls.exportedCalls(loader, moduleName, compiled.exportedFunctions(), engineState.javaClasses()),
                links,
                Objects.requireNonNull(compiled.stateSchema(), "stateSchema"),
                installation,
                compiled);
        snippets.purgeModule(moduleName);
        modulesByName.put(moduleName, module);
        dependantRegistrar.register(globals, moduleName, compiled.dependencies());
        var publications = compiled.publications();
        globals.reservePublications(moduleName, publications);
        var moduleInterface = Objects.requireNonNull(compiled.moduleInterface(), "moduleInterface");
        globals.publish(moduleInterface, publicationsOf(publications, false), new InstalledPublications(module));
        globals.addModuleInterface(moduleInterface);
        return new RestoredModule(compiled, module, linkageTable);
    }

    /// Makes the replacements of `restored`, a module a restore attached (milestone 7 design 10.1 phase 2): the
    /// restore calls it for each module in installation order, so that the function at a path two modules
    /// replaced is the one of the module later in the saved order, as in the saved VM.
    void replaceRestored(RestoredModule restored) {
        var compiled = restored.compiled();
        var moduleInterface = Objects.requireNonNull(compiled.moduleInterface(), "moduleInterface");
        var replacements = publicationsOf(compiled.publications(), true);
        globals.publish(moduleInterface, replacements, new InstalledPublications(restored.module()));
    }

    /// Returns the replacements among `publications` if `replacements`, else the new paths, in order.
    private static List<Publication> publicationsOf(List<Publication> publications, boolean replacements) {
        var chosen = new ArrayList<Publication>();
        for (var publication : publications) {
            if ((publication.replaced() != null) == replacements) {
                chosen.add(publication);
            }
        }
        return chosen;
    }

    /// Links `value`, the VM's value of the path `path` that a restore made and no unit asked for, whose
    /// function has the type `type`, to the path's call site.
    void linkRestoredPathValue(String path, FunctionValue value, FunctionType type) {
        if (value.slot().isLinked()) {
            return;
        }
        var added = reloadPublications == null ? null : reloadPublications.newEntry(path);
        if (added != null) {
            linkPathValue(value, added.callSite(), ModuleClassEmitter.methodTypeOf(type), added.publisherIndex());
            return;
        }
        var record = Objects.requireNonNull(globals.scope().lookup(path), "the definition of a restored path");
        var signature = (CallableSignature) record.signature();
        linkPathValue(
                value, globals.callSiteOf(path, signature), ModuleClassEmitter.methodTypeOf(type), publisherOf(path));
    }

    /// Registers the declared handlers of `restored`, of its installation (milestone 7 design 10.1 phase 3).
    void registerRestoredHandlers(RestoredModule restored) {
        var module = restored.module();
        registerHandlers(
                module.name(),
                module.links().moduleIndex(),
                module.installation(),
                restored.compiled().linkage(),
                restored.linkageTable());
    }

    /// Makes the restored module `moduleName` count as installed, its new variables initialised and its handlers
    /// registered (milestone 7 design 10.1 phase 3): the host may call its functions.
    void markRestoredInstalled(String moduleName) {
        var module = Objects.requireNonNull(modulesByName.get(moduleName), "a restored module");
        modulesByName.put(moduleName, module.withState(State.INSTALLED));
    }

    /// Returns the restored subscriptions not listed in their registries yet, roots of the recount until they
    /// are (milestone 7 design 10.1).
    Set<Subscription> pendingSubscriptions() {
        return pendingSubscriptions;
    }

    /// Ends a restore (milestone 7 design 10.1 phase 4): the next installation takes the number after
    /// `highestInstallation` (R2-m2).
    void commitRestore(long highestInstallation) {
        // The table lists the modules in installation order, which a later save writes as the saved order (10.2).
        var ordered = new ArrayList<>(modulesByName.values());
        ordered.sort(Comparator.comparingLong(InstalledModule::installation));
        modulesByName.clear();
        ordered.forEach(module -> modulesByName.put(module.name(), module));
        installations = highestInstallation;
        restoring = false;
    }

    /// Keeps the description of the function of each of `slots`, retired slots of an installation whose state
    /// schema is `schema`, for later saves.
    private void keepRetired(Set<FunctionSlot> slots, ModuleStateSchema schema) {
        for (var slot : slots) {
            var chain = SavedFunction.chainIn(schema, slot.identity());
            if (chain != null) {
                retiredFunctions.put(slot, chain);
            }
        }
    }

    /// Keeps `chain`, the description of the function of `slot`, a retired slot, then of its enclosing
    /// functions, innermost first, for later saves (milestone 7 design B5).
    void keepRetired(FunctionSlot slot, List<SavedFunction> chain) {
        retiredFunctions.put(slot, List.copyOf(chain));
    }

    /// Makes `former`, the description kept of the function of `slot` before a reload retired it, `null` if
    /// none was, the one kept again: the rollback of the reload.
    void reinstateRetired(FunctionSlot slot, @Nullable List<SavedFunction> former) {
        if (former == null) {
            retiredFunctions.remove(slot);
        } else {
            retiredFunctions.put(slot, former);
        }
    }

    /// Returns the description kept of the function of `slot`, a retired slot, or `null`.
    @Nullable
    List<SavedFunction> retiredFunction(FunctionSlot slot) {
        return retiredFunctions.get(slot);
    }

    /// Returns the save of the VM's state (milestone 7 design 3 to 5), which it takes between calls only (SP1):
    /// the pin stack and the arena are empty then (SP2), and the counts are recounted first if they are dirty,
    /// as the next host entry would. While the codecs run, every use of the VM is refused (SP3).
    ///
    /// @throws IllegalStateException if a host entry runs or the VM is being saved, if the pin stack or the
    ///     arena holds an entry (a runtime bug), if a Java object has no codec or a codec throws (W1)
    public byte[] save() {
        return save(null);
    }

    /// Returns the save of the state of the modules named `modules`, or of every module if it is `null`, as
    /// [#save()] does (design 5.13.3).
    ///
    /// @throws IllegalArgumentException if a module named is not installed
    /// @throws IllegalStateException as [#save()] does; if the saved state holds an active subscription of a module
    ///     left out, or a live coroutine one started
    public byte[] save(@Nullable Set<String> modules) {
        if (modules != null) {
            modules.forEach(this::installedModule);
        }
        entryState.requireNoTransaction("the VM cannot be saved during a transaction");
        entryState.requireBetweenCalls("a VM can be saved only between calls into it");
        var pinStack = entryState.pinStack();
        if (pinStack.depth() != 0) {
            throw new IllegalStateException(
                    "cannot save: the pin stack is not empty between calls: its depth is " + pinStack.depth());
        }
        if (pinStack.arenaTop() != 0) {
            throw new IllegalStateException(
                    "cannot save: the arena is not empty between calls: its top is " + pinStack.arenaTop());
        }
        entryState.recountIfDirty();
        entryState.setExclusive(true);
        try {
            var view = new VmSaveView(this, roots());
            return modules == null ? SaveWriter.write(view) : SaveWriter.writeSubset(view, modules);
        } finally {
            entryState.setExclusive(false);
        }
    }

    /// Runs `action` as one transactional call (milestone 8 design 10): commits the VM's state if it returns,
    /// rolls it back to what it was when the transaction began if a throwable leaves it, then rethrows that
    /// throwable. The calls into the VM the action makes share one call's share and depth (MT2); meanwhile the
    /// VM's modules, definitions and limits cannot change, and it cannot be saved (TX2).
    ///
    /// @throws IllegalStateException if a call, a transaction, a save, a restore or a reload is running, or the VM
    ///     is unusable; if the rollback throws, the VM then unusable
    public void transaction(Runnable action) {
        entryState.beginTransaction();
        // Once the transaction ended, committed or rolled back: a rolled-back change is no change (milestone 9
        // design 3.2).
        try (var _ = entryState.beginBatch()) {
            try {
                runTransaction(action);
            } finally {
                entryState.endTransaction();
            }
        }
    }

    /// Runs `action` as the transaction that began; in a timed VM, as the entry point `transaction`, whose code
    /// belongs to no module until its action enters one (milestone 9 design 4.1, 4.2).
    private void runTransaction(Runnable action) {
        var timer = entryState.activeTimer();
        if (timer == null) {
            Transaction.run(entryState, roots(), action);
            return;
        }
        var found = timer.enterEntry(timer.entryPointId(EntryPoint.transactionName()), Timer.KEEP_MODULE);
        try {
            Transaction.run(entryState, roots(), action);
        } finally {
            timer.exitEntry(found);
        }
    }

    /// Returns what each module consumed (milestone 9 design 4.1), in installation order.
    ///
    /// @throws IllegalStateException if the engine is not timed
    public List<Timing> moduleTimings() {
        return requireTimer().moduleTimings();
    }

    /// Returns what each entry point consumed (milestone 9 design 4.1), in the order of their first use.
    ///
    /// @throws IllegalStateException if the engine is not timed
    public List<Timing> entryPointTimings() {
        return requireTimer().entryPointTimings();
    }

    /// Sets every figure of the VM's timing back to 0 (milestone 9 design 4.1).
    ///
    /// @throws IllegalStateException if the engine is not timed
    public void resetTimings() {
        requireTimer().reset();
    }

    /// Turns this VM's timing on, or off if `on` is `false`, between calls; turning it off in a VM of an untimed
    /// engine does nothing.
    ///
    /// @throws IllegalStateException if it is turned on in a VM of an untimed engine, or during a call
    public void timing(boolean on) {
        entryState.requireBetweenCalls("a VM's timing can be turned on or off only between calls into it");
        if (entryState.timer() == null) {
            if (on) {
                throw new IllegalStateException("timing needs an engine built with timing(true)");
            }
            return;
        }
        entryState.setTiming(on);
    }

    private Timer requireTimer() {
        var timer = entryState.timer();
        if (timer == null) {
            throw new IllegalStateException("timing needs an engine built with timing(true)");
        }
        return timer;
    }

    /// Delivers the changes of watched values after the host wrote a variable or defined one, outside a call
    /// (milestone 9 design 3.2).
    public void afterHostWrite() {
        entryState.deliverIfWatched(null);
    }

    /// Returns a new watch of `path`, which calls `listener` once the value changed (milestone 9 design 3): in the
    /// installed module `moduleName`, a variable's name, then struct field names, joined by `.`; when
    /// `moduleName` is `null`, the longest prefix of `path` that is a global variable, then struct field names.
    ///
    /// @throws IllegalArgumentException if the path does not resolve, saying why
    /// @throws IllegalStateException if the VM is unusable or being saved
    public Watches.Watch watch(@Nullable String moduleName, String path, Runnable listener) {
        entryState.requireUsable();
        var segments = List.of(path.split("\\.", -1));
        var variableSegments = moduleName == null ? globalVariableSegments(path, segments) : 1;
        var variable = String.join(".", segments.subList(0, variableSegments));
        var fields = segments.subList(variableSegments, segments.size());
        var watches = entryState.watches();
        if (watches == null) {
            watches = new Watches(this);
            entryState.setWatches(watches);
        }
        return watches.add(moduleName, variable, fields, listener);
    }

    /// Returns how many segments of `path` the longest prefix that is a global variable has.
    ///
    /// @throws IllegalArgumentException if no prefix of `path` is a global variable
    private int globalVariableSegments(String path, List<String> segments) {
        for (var count = segments.size(); count > 0; count--) {
            var entry = globals.entry(String.join(".", segments.subList(0, count)));
            if (entry != null && !entry.retired() && isVariable(entry.record().signature())) {
                return count;
            }
        }
        throw new IllegalArgumentException("'" + path + "' names no global variable, nor a field of one");
    }

    private static boolean isVariable(Signature signature) {
        return signature instanceof VariableSignature
                || (signature instanceof PublishedSignature(var export)
                        && export instanceof ModuleExport.VariableExport);
    }

    /// Returns a description of the VM's modules, definitions and handlers, with the values of its variables
    /// (milestone 9 design 2).
    ///
    /// @throws IllegalStateException if the VM is unusable or being saved
    public Inspection inspect() {
        entryState.requireUsable();
        return new InspectionBuilder(this).build();
    }

    /// Returns the installed module `moduleName`, `null` if none is installed under that name.
    @Nullable
    InstalledModule installedModuleOrNull(String moduleName) {
        var module = modulesByName.get(moduleName);
        return module == null || module.state() != State.INSTALLED ? null : module;
    }

    /// Checks that the VM may be used: that it is not being saved (milestone 7 design 3.2, SP3).
    ///
    /// @throws IllegalStateException if it is
    public void requireUsable() {
        entryState.requireUsable();
    }

    /// Returns an instance of the host interface `functionalInterface` whose method calls the exported function
    /// `functionName`, already validated, of the installed module `moduleName` (design 5.1).
    ///
    /// @throws IllegalArgumentException if `functionalInterface` is not a host interface, the module is not
    ///     installed, it has no exported function of that name, or the interface's method does not match the
    ///     function's signature
    public <F> F function(String moduleName, String functionName, Class<F> functionalInterface) {
        var method = HostInterfaces.functionalMethod(
                functionalInterface, engineState.javaClasses().lookups());
        return function(moduleName, functionName, functionalInterface, method);
    }

    /// Returns an instance of `functionalInterface`, whose method `method` calls the exported function
    /// `functionName` of the installed module `moduleName`, as [#function(String, String, Class)] does, without
    /// checking that the interface is a host interface: the warm-up's are in a package the module does not export.
    ///
    /// @throws IllegalArgumentException if the module is not installed, it has no exported function of that name,
    ///     or the method does not match the function's signature
    <F> F function(String moduleName, String functionName, Class<F> functionalInterface, Method method) {
        var exported = exportedCall(moduleName, functionName);
        var mismatch =
                HostCalls.mismatch(moduleName, exported.function(), functionalInterface, method, hostForms(), false);
        if (mismatch != null) {
            throw new IllegalArgumentException(mismatch);
        }
        var call = HostCalls.callable(exported);
        if (call.scalarised()) {
            return ConvertedCalls.typedEntryPoint(
                    moduleName, call, functionalInterface, method, entryState, hostForms(), this::hostShape);
        }
        return HostCalls.typedEntryPoint(moduleName, call, functionalInterface, method, entryState);
    }

    /// Calls the exported function `functionName`, already validated, of the installed module `moduleName` with
    /// `arguments`, boxed; returns its result boxed, or `null` for a function without a value (design 5.1).
    ///
    /// @throws NullPointerException if an argument is `null` and its parameter's type is not nullable
    /// @throws IllegalArgumentException if the module is not installed, it has no exported function of that name,
    ///     or the arguments do not match the function's parameters
    /// @throws be.imgn.script.ScriptTrap if the call traps
    public @Nullable Object call(String moduleName, String functionName, @Nullable Object[] arguments) {
        var call = HostCalls.callable(exportedCall(moduleName, functionName));
        if (call.scalarised()) {
            return ConvertedCalls.call(moduleName, call, arguments, entryState, hostForms(), this::hostShape);
        }
        return HostCalls.call(moduleName, call, arguments, entryState);
    }

    /// Returns the value of the exported constant or module variable `name` of the installed module `moduleName`,
    /// in the form of the Java type `javaType` (design 5.19): a new Java object, never a view of the VM's storage.
    /// With `nonNull`, a form that reads `null` is refused ([HostForm#readsNull()]).
    ///
    /// @throws IllegalArgumentException if no module of that name is installed, it declares no constant or
    ///     variable `name`, does not export it, or its type cannot cross as `javaType`, or with `nonNull`, only
    ///     in a form that reads `null`
    /// @throws IllegalStateException if a restore runs the initialisers of the variables new to its state, from a
    ///     host function they call, and the variable's has not run yet
    public @Nullable Object value(String moduleName, String name, java.lang.reflect.Type javaType, boolean nonNull) {
        var module = installedModule(moduleName);
        var moduleInterface = Objects.requireNonNull(module.compiled().moduleInterface(), "moduleInterface");
        var what = "'" + name + "' of module '" + moduleName + "'";
        return switch (moduleInterface.export(name)) {
            case ModuleExport.ConstantExport(var _, var type, var value) ->
                Exports.constantValue(hostForm(type, javaType, nonNull, what), value);
            case ModuleExport.VariableExport(var _, var type, var _) -> {
                var form = hostForm(type, javaType, nonNull, what);
                var variable = Objects.requireNonNull(module.schema().variableNamed(name), name);
                var cells = new ArrayList<Object>();
                for (var cellName : variable.cellNames()) {
                    cells.add(module.links().cell(cellName));
                }
                if (!cells.isEmpty()) {
                    PendingVariables.checkHostRead(cells.getFirst());
                }
                yield form.read(new CellScalars(cells), consecutive(cells.size()), 0);
            }
            case ModuleExport.FunctionExport _ ->
                throw new IllegalArgumentException(what + " is a function: read a constant or a variable, or call "
                        + "the function with Vm.call() or Vm.function()");
            case ModuleExport.TypeExport _ ->
                throw new IllegalArgumentException(what + " is a type: read a constant or a variable");
            case null ->
                throw new IllegalArgumentException(
                        module.schema().variableNamed(name) != null
                                ? what + " is not exported: the host reads exported constants and variables only"
                                : "module '" + moduleName + "' exports no constant or variable '" + name
                                        + "': the host reads exported constants and variables only");
        };
    }

    /// Returns the exports of the installed module `moduleName` (design 5.19).
    ///
    /// @throws IllegalArgumentException if no module of that name is installed
    public List<Export> exports(String moduleName) {
        var module = installedModule(moduleName);
        var moduleInterface = Objects.requireNonNull(module.compiled().moduleInterface(), "moduleInterface");
        return Exports.of(moduleInterface, engineState.javaClasses());
    }

    private HostForm hostForm(
            be.imgn.script.internal.semantics.Type type,
            java.lang.reflect.Type javaType,
            boolean nonNull,
            String what) {
        return Exports.valueForm(
                hostForms(),
                type,
                javaType,
                nonNull,
                what,
                "Vm.optionalValue(), or as nullable with Vm.value(module, name)");
    }

    private static int[] consecutive(int count) {
        var slots = new int[count];
        for (var index = 0; index < count; index++) {
            slots[index] = index;
        }
        return slots;
    }

    /// Returns the builder of the forms the host's values take (design 5.19), made at its first use.
    HostForms hostForms() {
        var forms = hostForms;
        if (forms == null) {
            forms = new HostForms(engineState.javaClasses());
            hostForms = forms;
        }
        return forms;
    }

    /// Returns the shape of the storages of descriptor `descriptor` that the host's values make (design 5.19): one
    /// per descriptor, whose storages reach the VM's meter, if it has one.
    private ColumnShape hostShape(String descriptor) {
        return hostShapes.computeIfAbsent(descriptor, this::newShape);
    }

    /// Returns the exported function `functionName` of the installed module `moduleName`, with its call site if the
    /// host can call it: only installed modules are callable, not one whose initialiser runs (design 5.2).
    private HostCalls.ExportedCall exportedCall(String moduleName, String functionName) {
        var module = modulesByName.get(moduleName);
        if (module == null) {
            throw new IllegalArgumentException("no module named '" + moduleName + "' is installed");
        }
        if (module.state() != State.INSTALLED) {
            throw new IllegalArgumentException("module '" + moduleName
                    + "' is being installed: its functions can be called once its top-level statements have run");
        }
        var call = module.exportedFunctions().get(functionName);
        if (call == null) {
            throw HostCalls.noExportedFunction(moduleName, functionName);
        }
        return call;
    }

    /// Resolves the linkage list of a unit in this VM (design 2.5): the services, the generator, the return
    /// registers, a new cell for each module variable, so that a module installed in two VMs, or installed again
    /// after its initialiser failed, has cells of its own, the VM's cell of each global variable, and of each
    /// scalar of one of a struct type, the call site of each host function and of each published function
    /// (milestone 6 design 7.2), the VM's value of each published function's path, the engine's exception mapping
    /// of each mapped Java member (milestone 3 design 7.5), the entries of collections
    /// ([#resolveCollectionLinkage]), a new immortal value of each function of the module `moduleName` the unit
    /// takes as a value and of each of its lambdas that captures nothing, a new slot of each of its lambdas that
    /// captures, all linked once the unit is defined ([FunctionConstants]), the VM's converter to each host
    /// functional interface the unit converts to (milestone 6 design 5.2, [AdapterUnits]), the VM's call site of
    /// each event it raises and, for the installation `installation` of a module, its subscriber of each event it
    /// subscribes to (milestone 6 design 9.3), the VM's starter of coroutines of the module starting them, and a
    /// new resume slot of each coroutine function of the module (milestone 10 design 4.1).
    private List<Object> resolveLinkage(List<LinkageRequest> requests, ModuleLinks links, long installation) {
        var entries = new ArrayList<Object>();
        // Looked up only, never iterated: the shapes of this unit, by descriptor.
        var shapes = new HashMap<String, ColumnShape>();
        for (var request : requests) {
            entries.add(
                    switch (request) {
                        case LinkageRequest.Services _,
                                LinkageRequest.Meter _,
                                LinkageRequest.Random _,
                                LinkageRequest.ReturnRegisters _,
                                LinkageRequest.JavaAdapter _ -> vmObjectOf(request);
                        case LinkageRequest.ModuleVariable variable -> newCell(variable, links);
                        case LinkageRequest.ImportedVariable variable ->
                            installedLinks(variable.module()).cell(variable.name());
                        case LinkageRequest.ImportedFunction _, LinkageRequest.ModuleMethod _ ->
                            scriptCallSiteOf(request);
                        case LinkageRequest.GlobalVariable _,
                                LinkageRequest.GlobalScalar _,
                                LinkageRequest.GlobalFunction _,
                                LinkageRequest.GlobalFunctionValue _ -> globalEntryOf(request);
                        case LinkageRequest.ExceptionMapping mapping ->
                            engineState
                                    .javaClasses()
                                    .exceptionMapping(
                                            mapping.seenThrough(), mapping.memberName(), mapping.descriptor());
                        case LinkageRequest.FunctionConstant _,
                                LinkageRequest.LambdaConstant _,
                                LinkageRequest.DeclaredHandler _,
                                LinkageRequest.FunctionSlotEntry _,
                                LinkageRequest.CoroutineSlot _ -> functionEntryOf(request, links);
                        case LinkageRequest.Event _,
                                LinkageRequest.EventSubscriber _,
                                LinkageRequest.CoroutineStarter _ -> dispatchEntryOf(request, links, installation);
                        case LinkageRequest.CollectionLinkage collectionRequest ->
                            resolveCollectionLinkage(collectionRequest, shapes);
                    });
        }
        return entries;
    }

    /// Returns the script call site `request` names, an imported function or a method of the module whose scope a
    /// console snippet is compiled in (milestone 9 design 5.2), in the links of the module's installation.
    private MutableCallSite scriptCallSiteOf(LinkageRequest request) {
        return switch (request) {
            case LinkageRequest.ImportedFunction function ->
                installedLinks(function.module()).callSite(function.methodName(), function.descriptor());
            case LinkageRequest.ModuleMethod method ->
                installedLinks(method.module()).callSite(method.methodName(), method.descriptor());
            default -> throw new IllegalArgumentException("not the request of a script call site: " + request);
        };
    }

    /// Returns the entry of `request`, through which code raises an event, subscribes to one or starts coroutines,
    /// for the installation `installation` whose links are `links`.
    private Object dispatchEntryOf(LinkageRequest request, ModuleLinks links, long installation) {
        return switch (request) {
            case LinkageRequest.Event event -> events.callSite(event.path());
            case LinkageRequest.EventSubscriber subscriber -> subscriberOf(subscriber, links, installation);
            case LinkageRequest.CoroutineStarter starter -> starterOf(starter, links);
            default -> throw new IllegalArgumentException("not the request of a dispatch entry: " + request);
        };
    }

    /// Returns the starter of coroutines `request` names (milestone 10 design 4.1): the VM's scheduler with the
    /// index of the starting module, the unit's own, whose links are `links`, or the installed module whose scope
    /// a console snippet is compiled in.
    private CoroutineStarter starterOf(LinkageRequest.CoroutineStarter request, ModuleLinks links) {
        var module = request.module();
        var index = module.equals(links.moduleName()) ? links.moduleIndex() : indexOfInstalled(module);
        return new CoroutineStarter(scheduler, index, request.owning());
    }

    /// Returns the subscriber `request` names, for the installation `installation` of the module `moduleName`.
    ///
    /// @throws IllegalStateException for a unit that is no module's installation, which the compiler never
    ///     causes: a snippet cannot subscribe (E0309)
    private EventSubscriber subscriberOf(LinkageRequest.EventSubscriber request, ModuleLinks links, long installation) {
        if (installation == NO_INSTALLATION) {
            throw new IllegalStateException("a snippet cannot subscribe to event '" + request.path() + "'");
        }
        return events.subscriber(request.path(), links.moduleName(), links.moduleIndex(), installation);
    }

    /// Returns the entry of `request`, that of a global definition: the VM's cell of a global variable, or of a
    /// scalar of one of a struct type, the call site of a global function, or the value of a published
    /// function's path.
    private Object globalEntryOf(LinkageRequest request) {
        var added = reloadPublications == null ? null : addedEntryOf(request);
        if (added != null) {
            return added;
        }
        return switch (request) {
            case LinkageRequest.GlobalVariable variable -> globals.cellOf(variable.path(), variable.signature());
            case LinkageRequest.GlobalScalar scalar ->
                globals.scalarCellOf(scalar.path(), scalar.signature(), scalar.scalar());
            case LinkageRequest.GlobalFunction function -> globals.callSiteOf(function.path(), function.signature());
            case LinkageRequest.GlobalFunctionValue value -> pathValue(value);
            default -> throw new IllegalArgumentException("not the request of a global definition: " + request);
        };
    }

    /// Returns the call site of the function `request` names that a reload links the units of its batch to because
    /// it adds or changes the path: the new entry's; `null` for any other request. A published variable is read
    /// through its module's cells ([LinkageRequest.ImportedVariable]), and a path's value is [#pathValue]'s.
    private @Nullable Object addedEntryOf(LinkageRequest request) {
        var publications = Objects.requireNonNull(reloadPublications, "a reload");
        if (request instanceof LinkageRequest.GlobalFunction function) {
            var entry = publications.newEntry(function.path());
            return entry == null ? null : entry.callSite();
        }
        return null;
    }

    /// Returns the VM's installation constant of the slot of the published function's path `request` names
    /// (milestone 6 design 1.4, 2.1): an immortal value, created the first time a unit asks for it, whose
    /// target is the dynamic invoker of the path's call site, so that a call through it runs what the path
    /// names then, a replacement included.
    private FunctionValue pathValue(LinkageRequest.GlobalFunctionValue request) {
        var path = request.path();
        var publications = reloadPublications;
        if (publications != null && publications.changes(path)) {
            var value = publications.newPathValue(path);
            var entry = Objects.requireNonNull(publications.newEntry(path), "the new entry of a path");
            if (!value.slot().isLinked()) {
                linkPathValue(value, entry.callSite(), request.descriptor(), entry.publisherIndex());
            }
            return value;
        }
        var value = pathValues.get(path);
        if (value == null) {
            value = FunctionSlot.unlinked(FunctionIdentity.globalPath(path), CaptureLayout.none())
                    .immortalValue();
            pathValues.put(path, value);
        }
        // A restore may have made the value before any unit asked for it.
        if (!value.slot().isLinked()) {
            linkPathValue(
                    value, globals.callSiteOf(path, request.signature()), request.descriptor(), publisherOf(path));
        }
        return value;
    }

    /// Links `value`, the VM's value of a path, to the dynamic invoker of the path's call site `callSite`, whose
    /// method type is `descriptor`, `(P...)R` scalarised, and to `publisher`, the holder of the index of the module
    /// that publishes the path, which its entry keeps (milestone 8 plan refinement 17), `null` for an engine's
    /// definition, which no module publishes.
    private static void linkPathValue(
            FunctionValue value, CallSite callSite, MethodTypeDesc descriptor, @Nullable ModuleIndex publisher) {
        HostCallShapes.ensureScriptCallLinked(descriptor);
        var target = MethodHandles.dropArguments(callSite.dynamicInvoker(), 0, FunctionValue.class);
        if (publisher == null) {
            value.slot().link(target);
        } else {
            value.slot().linkPath(target, publisher);
        }
    }

    /// Returns the holder of the index of the module that publishes the path `path`, `null` if the engine defines it.
    private @Nullable ModuleIndex publisherOf(String path) {
        var entry = globals.entry(path);
        return entry == null ? null : entry.publisherIndex();
    }

    /// Returns the index of the module named `moduleName`, installed or being installed, [ModuleIndex#NONE] if there
    /// is none.
    private int indexOfInstalled(String moduleName) {
        var module = modulesByName.get(moduleName);
        return module == null ? ModuleIndex.NONE : module.links().moduleIndex();
    }

    /// Returns a new cell for the module variable `variable`, recorded in `links`; or the cell `links` has of that
    /// name, one a reload keeps of the installation it replaces (milestone 7 design 11.2).
    private static Object newCell(LinkageRequest.ModuleVariable variable, ModuleLinks links) {
        var kept = links.existingCell(variable.name());
        if (kept != null) {
            return kept;
        }
        var cell = Cells.newCell(variable.type());
        links.addCell(variable.name(), cell);
        return cell;
    }

    /// Returns the entry of `request`, a function slot's request: a new slot or immortal value of the unit's
    /// module, whose links are `links`, or the immortal value of another module's function or lambda, of its
    /// installation (milestone 6 design 6.6).
    private Object functionEntryOf(LinkageRequest request, ModuleLinks links) {
        if (FunctionConstants.isOwn(links.moduleName(), request)) {
            return FunctionConstants.create(links, request);
        }
        return installedLinks(ModuleLinks.identityOf(request).module()).importedValue(request);
    }

    /// Returns the links of the installed module `moduleName`, which a unit whose interface fingerprints match
    /// the installed module's links (milestone 6 design 6.5).
    private ModuleLinks installedLinks(String moduleName) {
        var reloading = reloadLinks == null ? null : reloadLinks.get(moduleName);
        if (reloading != null) {
            return reloading;
        }
        var module = modulesByName.get(moduleName);
        if (module == null || (module.state() != State.INSTALLED && !restoring)) {
            throw new IllegalStateException("module '" + moduleName + "' is not installed");
        }
        return module.links();
    }

    /// Resolves an entry that is an object of this VM: its services, its generator, its return registers, or its
    /// converter to a host functional interface, made the first time a unit of the VM needs it.
    private Object vmObjectOf(LinkageRequest request) {
        return switch (request) {
            case LinkageRequest.Services _ -> services;
            case LinkageRequest.Meter _ -> Objects.requireNonNull(meter, "the meter of an unmetered VM");
            case LinkageRequest.Random _ -> random;
            case LinkageRequest.ReturnRegisters _ -> registers;
            case LinkageRequest.JavaAdapter adapter ->
                javaAdapters.computeIfAbsent(
                        adapter.functionalInterface().javaClass(),
                        functionalInterface ->
                                AdapterUnits.converterOf(engineState, functionalInterface, registers, entryState));
            default -> throw new IllegalArgumentException("not the request of an object of the VM: " + request);
        };
    }

    /// Resolves an entry of the runtime of collections for a unit whose shapes so far are `shapes`, by descriptor
    /// (milestone 5 design 8.4): the VM's pin stack, or the unit's own shape or immortal empty storage of a
    /// descriptor, the two sharing one shape.
    private Object resolveCollectionLinkage(LinkageRequest.CollectionLinkage request, Map<String, ColumnShape> shapes) {
        return switch (request) {
            case LinkageRequest.PinStack _ -> entryState.pinStack();
            case LinkageRequest.CollectionShape shape -> shapes.computeIfAbsent(shape.descriptor(), this::newShape);
            case LinkageRequest.EmptyCollection empty ->
                emptyStorage(shapes.computeIfAbsent(empty.descriptor(), this::newShape));
            case LinkageRequest.HostArray hostArray -> hostArrayStorage(hostArray.name());
        };
    }

    /// Returns a new shape of the descriptor `descriptor`, whose storages reach the VM's meter, if it has one
    /// (milestone 8 design AL6).
    private ColumnShape newShape(String descriptor) {
        return new ColumnShape(descriptor, meter);
    }

    /// Returns the VM's storage of the host array `name`, which the unit's engine declares (design 6.4).
    private ColumnStorage hostArrayStorage(String name) {
        var binding = hostArrays.get(name);
        if (binding == null) {
            throw new IllegalStateException("the engine declares no host array '" + name + "'");
        }
        return binding.storage();
    }

    /// Returns a new immortal empty storage of shape `shape`: a map's for the shape of a map's entries, an array's or
    /// a list's otherwise (milestone 5 design 2.4).
    private static Object emptyStorage(ColumnShape shape) {
        return shape.isMap() ? MapStorage.createEmpty(shape) : ColumnStorage.createEmpty(shape);
    }

    /// Rebuilds the scheduler's per-module counts of live coroutines, for a recount
    /// ([Scheduler#recountCoroutines()]).
    private void recountCoroutines() {
        scheduler.recountCoroutines();
    }

    /// Returns the counted references outside storages, the roots of a recount ([VmRoots#countRoots()]).
    List<VmCounts.Root> countRoots() {
        return roots().countRoots();
    }

    /// Returns the roots of the VM's state (milestone 8 design TX4): what its saves, recounts and transactions read.
    VmRoots roots() {
        return new VmRoots(this, modulesByName, pendingSubscriptions);
    }

    /// Returns the positions of the unit of the module installed, or being installed, whose class loader is named
    /// `loaderName`, `null` if there is none (design 5.6): what the frames of a `call depth exceeded` trap made
    /// from a stack overflow are resolved by. A snippet's unit is not found, every snippet's loader having one
    /// name.
    private @Nullable UnitPositions positionsOfUnit(String loaderName) {
        if (!loaderName.startsWith(ScriptStacks.LOADER_NAME_PREFIX)) {
            return null;
        }
        var module = modulesByName.get(loaderName.substring(ScriptStacks.LOADER_NAME_PREFIX.length()));
        return module == null ? null : module.loader().positions();
    }

    /// Returns the state the VM's host entries keep: its pin stack and whether its counts are dirty; for the checks of
    /// tests.
    HostEntryState entryState() {
        return entryState;
    }

    /// Defines a compiled unit, validated against the current definitions, in a new class loader whose linkage table
    /// is resolved in this VM.
    private ScriptClassLoader defineUnit(CompilationResult compiled) {
        var links = new ModuleLinks(compiled.moduleName(), meter, ModuleIndex.NONE);
        return defineAndLink(compiled, resolveLinkage(compiled.linkage(), links, NO_INSTALLATION), links);
    }

    /// Defines a compiled unit in a new class loader whose linkage table is `linkageTable`, then links the
    /// slots of the functions the unit takes as values to their methods, before any of its code runs. The shape
    /// of each call through a function value it makes is pre-linked first, at the host's depth
    /// ([HostCallShapes]). A unit makes call sites and function values of the modules it links that no unit before
    /// it may have made: those of a disabled module are retargeted to the `module disabled` trap as the module's
    /// others are, so that an importer installed or reloaded while it is disabled, or a console line in its scope,
    /// cannot call into it (milestone 8 design FI3, milestone 9 design 5.2).
    private ScriptClassLoader defineAndLink(CompilationResult compiled, List<Object> linkageTable, ModuleLinks links) {
        for (var type : compiled.valueCallTypes()) {
            HostCallShapes.ensureValueCallLinked(type);
        }
        var loader = unitDefiner.define(compiled, linkageTable);
        FunctionConstants.link(loader, links, compiled.linkage(), linkageTable);
        for (var linked : compiled.linkedModules()) {
            var module = modulesByName.get(linked);
            if (module != null) {
                faults.disableNewTargets(module);
            }
        }
        return loader;
    }

    /// Returns the module named `moduleName`, installed or being installed, or `null` if there is none; for
    /// tests.
    @Nullable
    InstalledModule module(String moduleName) {
        return modulesByName.get(moduleName);
    }

    /// Returns the modules installed or being installed, in the order their installations began; for tests.
    List<InstalledModule> modules() {
        return List.copyOf(modulesByName.values());
    }

    /// Returns the class loaders of the installed units; for tests.
    List<ScriptClassLoader> unitLoaders() {
        return modulesByName.values().stream().map(InstalledModule::loader).toList();
    }

    /// Defines a compiled unit in a new class loader whose linkage table is `linkageTable`.
    @FunctionalInterface
    interface UnitDefiner {
        ScriptClassLoader define(CompilationResult compiled, List<Object> linkageTable);
    }

    /// Registers `moduleName` in `globals` as a dependant of each of its `dependencies`.
    @FunctionalInterface
    interface DependantRegistrar {
        void register(GlobalState globals, String moduleName, List<Dependency> dependencies);
    }

    /// A module installed by a restore, with the resolved entries of its linkage.
    ///
    /// @param compiled the compiled module
    /// @param module the module in the VM's table
    /// @param linkageTable the resolved entries of its linkage, in order
    record RestoredModule(CompilationResult compiled, InstalledModule module, List<Object> linkageTable) {

        RestoredModule {
            linkageTable = List.copyOf(linkageTable);
        }
    }
}
