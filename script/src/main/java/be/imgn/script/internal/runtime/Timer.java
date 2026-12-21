package be.imgn.script.internal.runtime;

import be.imgn.script.Timing;
import be.imgn.script.internal.inspect.InspectionText;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.runtime.support.Meter;
import be.imgn.script.internal.runtime.support.ModuleIndex;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MutableCallSite;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;
import org.jspecify.annotations.Nullable;

/// The timing of one VM of a timed engine (milestone 9 design 4): the time, the calls and, in a metered VM, the
/// steps and bytes of its budgets that each module and each entry point consumed.
///
/// **Attribution** (design 4.2). The module whose code was entered last is charged, inclusive of what that code
/// calls. The current module changes at every host entry with an owner, nested or not, and at every handler of every
/// dispatch, and is restored when the inner part ends: the timer keeps a stack of the modules to return to, one level
/// per running host entry and per running dispatch. At each change, the timer charges the module it leaves with the
/// time since the last change, read from its clock, and with the steps and bytes left in the meter's running share
/// that decreased since then. The meter changes shares only at an outermost entry, before the timer runs, and in a
/// dispatch or around the event trap listener, which call [#charge()] before the change and [#rebaseline()] after it,
/// so that no share's figures mix with another's.
///
/// **Modules** are timed by name, so that a reload, or a removal and a new installation, which may give a
/// module a new index, continues its figures; an index maps to its name when the VM gives it
/// ([#nameModule(int, String)]). **Entry points** are the outermost host entries (design 4.1): each is charged
/// once it ends, with everything its call consumed.
///
/// A host entry records the depth of the stack it found and restores it however it ends, which also ends the
/// dispatches a throwable left inside it; a dispatch's end does nothing once its host entry restored the stack.
///
/// **On and off.** The host turns a VM's timing off and on between calls (`Vm.timing(boolean)`): the timing layer of
/// each host entry stands behind a guard on [#onTest()], a constant the JIT folds, so a VM whose timing is off runs
/// its entries as an untimed engine's; the VM's dispatches and transactions skip the timer while it is off.
///
/// Used on the VM's thread only.
public final class Timer {

    /// What a host entry without an owner passes for its module: the current module stays.
    static final int KEEP_MODULE = -1;

    private static final MethodHandle ON = MethodHandles.constant(boolean.class, true);

    private static final MethodHandle OFF = MethodHandles.constant(boolean.class, false);

    /// The module id of no module, under which the time of code of no module is charged: a global-scope snippet's,
    /// a transaction's or a raise's until a handler or an entry with an owner runs.
    private static final int NO_MODULE = 0;

    /// The levels the stack of modules has room for before it grows.
    private static final int INITIAL_DEPTH = 8;

    private final LongSupplier clock;

    /// Whether the timer runs: the target of the guard of every timing layer ([#onTest()]).
    private final MutableCallSite on = new MutableCallSite(ON);

    /// The VM's meter, `null` in an unmetered VM, whose steps and bytes are 0.
    private final @Nullable Meter meter;

    /// The figures of each module, by module id: the order in which the VM first named the modules, which is their
    /// installation order; [#NO_MODULE] first.
    private final List<Account> modules = new ArrayList<>();

    private final Map<String, Integer> moduleIds = new HashMap<>();

    /// The module id of each module index the VM gave, [#NO_MODULE] for an index it did not name.
    private int[] moduleIdsByIndex = new int[INITIAL_DEPTH];

    /// The figures of each entry point, by entry-point id, in the order the entry points were first named.
    private final List<Account> entryPoints = new ArrayList<>();

    private final Map<String, Integer> entryPointIds = new HashMap<>();

    /// The entry-point id of each function a Java callback called, by the function's identity.
    private final Map<FunctionIdentity, Integer> callbackIds = new HashMap<>();

    /// The modules to return to, one per running host entry and dispatch, innermost last.
    private int[] savedModules = new int[INITIAL_DEPTH];

    private int depth;

    /// The module id charged now.
    private int current = NO_MODULE;

    /// The clock's reading, and the steps and bytes left in the meter's running share, at the last charge.
    private long lastTime;

    private long lastStepsLeft;
    private long lastBytesLeft;

    /// The entry-point id of the running outermost entry.
    private int runningEntryPoint;

    /// What the running outermost entry consumed so far.
    private long runningNanoseconds;

    private long runningSteps;
    private long runningBytes;

    /// The number of entry points used so far, which orders them by first use.
    private long uses;

    /// Creates the timer of a VM whose meter is `meter`, `null` if it is unmetered, reading the time from `clock`, in
    /// nanoseconds.
    Timer(@Nullable Meter meter, LongSupplier clock) {
        this.meter = meter;
        this.clock = clock;
        modules.add(new Account(""));
    }

    /// Returns the test `()boolean` of whether this timer runs, which guards the timing layer of each host entry.
    MethodHandle onTest() {
        return on.dynamicInvoker();
    }

    /// Makes this timer run, or stop if `running` is `false`; called between calls only.
    public void setRunning(boolean running) {
        on.setTarget(running ? ON : OFF);
    }

    /// Names `name` the module of index `moduleIndex`, which a new installation of it gets.
    public void nameModule(int moduleIndex, String name) {
        if (moduleIndex >= moduleIdsByIndex.length) {
            moduleIdsByIndex = Arrays.copyOf(moduleIdsByIndex, Math.max(moduleIndex + 1, moduleIdsByIndex.length * 2));
        }
        moduleIdsByIndex[moduleIndex] = moduleId(name);
    }

    /// Returns the module id of the module `name`, a new one if it has none.
    int moduleId(String name) {
        var id = moduleIds.get(name);
        if (id == null) {
            id = modules.size();
            modules.add(new Account(name));
            moduleIds.put(name, id);
        }
        return id;
    }

    /// Returns the entry-point id of the entry point `name`, a new one if it has none.
    int entryPointId(String name) {
        var id = entryPointIds.get(name);
        if (id == null) {
            id = entryPoints.size();
            entryPoints.add(new Account(name));
            entryPointIds.put(name, id);
        }
        return id;
    }

    /// Begins a host entry of the entry point `entryPoint` whose code belongs to the module `module`, a module id,
    /// or [#KEEP_MODULE] for an entry without an owner; returns the depth of the stack it found, which
    /// [#exitEntry(int)] restores.
    int enterEntry(int entryPoint, int module) {
        var found = depth;
        if (found == 0) {
            begin(entryPoint);
        } else {
            charge();
        }
        push();
        if (module != KEEP_MODULE) {
            switchTo(module);
        }
        return found;
    }

    /// Begins the host entry of a Java callback, which calls `value`: its module is the function's, read from the
    /// value's slot (design 4.2), and its entry point is named by the function's identity. Returns the depth of the
    /// stack it found.
    int enterCallback(FunctionValue value) {
        var slot = value.slot();
        var found = depth;
        if (found == 0) {
            begin(callbackId(slot.identity()));
        } else {
            charge();
        }
        push();
        switchTo(moduleIdOfIndex(slot.moduleIndex()));
        return found;
    }

    /// Ends a host entry that found the stack at `found`, however it ends: charges the module it leaves, and
    /// restores the module and the stack it found; the outermost entry charges its entry point.
    void exitEntry(int found) {
        charge();
        restore(found);
        if (found == 0) {
            entryPoints.get(runningEntryPoint).add(1, runningNanoseconds, runningSteps, runningBytes);
        }
    }

    /// Begins a dispatch, whose handlers switch the current module, and returns the depth of the stack it found,
    /// which [#endDispatch(int)] restores.
    public int beginDispatch() {
        var found = depth;
        push();
        return found;
    }

    /// Makes the module of index `moduleIndex`, a handler's (milestone 8 design ED1), the current one, counting a
    /// call: what a dispatch does before each handler, after [#charge()] and any change of share.
    public void startHandler(int moduleIndex) {
        switchTo(moduleIdOfIndex(moduleIndex));
        rebaseline();
    }

    /// Ends a dispatch that found the stack at `found`: charges the module it leaves and restores the module it
    /// found, unless the host entry the dispatch ran in did already, a throwable having left both. The caller
    /// calls [#rebaseline()] after any change of share that follows.
    public void endDispatch(int found) {
        if (depth > found) {
            charge();
            restore(found);
        }
    }

    /// Charges the current module with the time, steps and bytes consumed since the last charge: what a change of
    /// the meter's share is preceded by.
    public void charge() {
        var now = clock.getAsLong();
        var nanoseconds = now - lastTime;
        lastTime = now;
        var steps = 0L;
        var bytes = 0L;
        var running = meter;
        if (running != null) {
            var stepsLeft = running.stepsLeft();
            var bytesLeft = running.bytesLeft();
            steps = lastStepsLeft - stepsLeft;
            bytes = lastBytesLeft - bytesLeft;
            lastStepsLeft = stepsLeft;
            lastBytesLeft = bytesLeft;
        }
        modules.get(current).add(0, nanoseconds, steps, bytes);
        runningNanoseconds += nanoseconds;
        runningSteps += steps;
        runningBytes += bytes;
    }

    /// Reads again the steps and bytes left in the meter's running share: what a change of share is followed by.
    public void rebaseline() {
        var running = meter;
        if (running != null) {
            lastStepsLeft = running.stepsLeft();
            lastBytesLeft = running.bytesLeft();
        }
    }

    /// Returns the figures of every module charged since the VM's creation or the last [#reset()], in installation
    /// order.
    List<Timing> moduleTimings() {
        var timings = new ArrayList<Timing>();
        for (var id = NO_MODULE + 1; id < modules.size(); id++) {
            var account = modules.get(id);
            if (account.charged()) {
                timings.add(account.timing());
            }
        }
        return List.copyOf(timings);
    }

    /// Returns the figures of every entry point used since the VM's creation or the last [#reset()], in the order of
    /// their first use.
    List<Timing> entryPointTimings() {
        return entryPoints.stream()
                .filter(account -> account.calls > 0)
                .sorted(Comparator.comparingLong(account -> account.firstUse))
                .map(Account::timing)
                .toList();
    }

    /// Sets every figure back to 0, the running entry's included.
    void reset() {
        modules.forEach(Account::clear);
        entryPoints.forEach(Account::clear);
        runningNanoseconds = 0;
        runningSteps = 0;
        runningBytes = 0;
    }

    /// Begins an outermost entry of the entry point `entryPoint`: the time between calls is no one's.
    private void begin(int entryPoint) {
        runningEntryPoint = entryPoint;
        runningNanoseconds = 0;
        runningSteps = 0;
        runningBytes = 0;
        lastTime = clock.getAsLong();
        rebaseline();
    }

    private void push() {
        if (depth == savedModules.length) {
            savedModules = Arrays.copyOf(savedModules, depth * 2);
        }
        savedModules[depth] = current;
        depth++;
    }

    private void restore(int found) {
        current = savedModules[found];
        depth = found;
    }

    private void switchTo(int module) {
        current = module;
        modules.get(module).calls++;
    }

    private int moduleIdOfIndex(int moduleIndex) {
        return moduleIndex != ModuleIndex.NONE && moduleIndex < moduleIdsByIndex.length
                ? moduleIdsByIndex[moduleIndex]
                : NO_MODULE;
    }

    private int callbackId(FunctionIdentity identity) {
        var id = callbackIds.get(identity);
        if (id == null) {
            id = entryPointId(EntryPoint.callbackName(InspectionText.functionName(identity)));
            callbackIds.put(identity, id);
        }
        return id;
    }

    /// The figures of a module or an entry point.
    private final class Account {

        private final String name;
        private long calls;
        private long nanoseconds;
        private long steps;
        private long bytes;

        /// The number of entry points used before this one's first use since the last reset.
        private long firstUse;

        Account(String name) {
            this.name = name;
        }

        void add(long moreCalls, long moreNanoseconds, long moreSteps, long moreBytes) {
            if (calls == 0 && moreCalls > 0) {
                firstUse = uses++;
            }
            calls += moreCalls;
            nanoseconds += moreNanoseconds;
            steps += moreSteps;
            bytes += moreBytes;
        }

        /// Returns whether anything was charged to it since the last reset: a module that was current when the
        /// figures were reset is charged without a new call.
        boolean charged() {
            return calls > 0 || nanoseconds > 0 || steps > 0 || bytes > 0;
        }

        void clear() {
            calls = 0;
            nanoseconds = 0;
            steps = 0;
            bytes = 0;
        }

        Timing timing() {
            return new Timing(name, calls, nanoseconds, steps, bytes);
        }
    }
}
