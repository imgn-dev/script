package be.imgn.script.testsuite;

import be.imgn.script.ResourceLimits;
import be.imgn.script.ScriptTrap;
import be.imgn.script.TrapKind;
import be.imgn.script.Vm;
import be.imgn.script.internal.runtime.ScriptClassLoader;
import be.imgn.script.internal.runtime.VmInvariants;
import be.imgn.script.internal.runtime.support.Meter;
import be.imgn.script.internal.runtime.support.RuntimeHooks;
import be.imgn.script.internal.runtime.support.Scheduler;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// The hook of the limit sweep (milestone 8 design 16.2, plan refinement 4), which a run installs on its thread
/// ([RuntimeHooks#install]): each metered VM the run creates gets a meter that tells it of each charge of the
/// execution budget and each addition to the depth before making it ([Swept]). It counts the charges of each limit,
/// in the order the meters report them, and either records the **site** of each, with its first and last ordinal
/// (the first run, the only one that walks the stack), or traps at one ordinal of one limit (an injection's rerun).
/// A [Site] is the innermost frame of script code below the charge; a host entry's addition to the depth has the
/// fixed site [#HOST_ENTRY].
///
/// A transactional leg's hook (design 16.2 point 3) counts only the charges made inside the transactions of a
/// `// setup: transactional` run, which it learns of as the run's [StandardTestHost.Transactions]: they have sites and
/// ordinals of their own, since a transaction's copies charge more. An aborting hook injects nothing, and has the
/// action of every transaction throw a host exception once its section ran.
final class LimitSweep implements RuntimeHooks.Hook, StandardTestHost.Transactions {

    /// The site of every host entry's addition to the depth.
    static final Site HOST_ENTRY = new Site("<host entry>", "", -1);

    /// The site of every growth of the VM size that no script code below it made: a host's argument converted
    /// into a collection, for one.
    static final Site HOST_CODE = new Site("<host code>", "", -1);

    /// The site of every charge the scheduler of coroutines makes itself, below no script code (milestone 10 design
    /// 3.3, 7.1): a tick's dispatch depth, a coroutine's trap, whose script code the trap ended, and the sort of
    /// the waiters of a coroutine that finished.
    static final Site TICK = new Site("<tick>", "", -1);

    /// The limits whose traps the sweep injects, as of plan step 7.
    static final Set<TrapKind> LIMITS = Set.of(
            TrapKind.EXECUTION_BUDGET_EXCEEDED,
            TrapKind.CALL_DEPTH_EXCEEDED,
            TrapKind.VM_SIZE_EXCEEDED,
            TrapKind.ALLOCATION_BUDGET_EXCEEDED);

    /// The methods of the scheduler whose own charges have the site [#TICK]: the dispatch depth of a tick, a
    /// coroutine's trap and the sort of waiters.
    private static final Set<String> TICK_CHARGES = Set.of("tick", "trapped", "chargeSort");

    private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    private final Map<TrapKind, Integer> counts = new EnumMap<>(TrapKind.class);
    private final Map<Key, Charges> sites = new LinkedHashMap<>();
    private final @Nullable Injection injection;
    private final Leg leg;

    /// Whether a first run records the sites of the VM size and the allocation budget, which nearly every
    /// allocation reaches: a site is found by walking the stack, which only a share of the files can afford
    /// (plan amendment 4.11).
    private final boolean recordsSizes;
    private @Nullable Site injectedAt;
    private boolean on = true;
    private boolean inTransaction;

    private LimitSweep(@Nullable Injection injection, Leg leg, boolean recordsSizes) {
        this.injection = injection;
        this.leg = leg;
        this.recordsSizes = recordsSizes;
    }

    /// Returns the hook of a first run of the leg `leg`, which records every site, those of the VM size if
    /// `recordsSizes`.
    static LimitSweep recording(Leg leg, boolean recordsSizes) {
        return new LimitSweep(null, leg, recordsSizes);
    }

    /// Returns the hook of the rerun of `injection`, in the leg `leg`.
    static LimitSweep injecting(Injection injection, Leg leg) {
        return new LimitSweep(injection, leg, false);
    }

    /// Returns the hook of the transactional leg's rerun whose every transaction the host aborts after its section.
    static LimitSweep aborting() {
        return new LimitSweep(null, Leg.ABORTING, false);
    }

    @Override
    public void running(boolean running) {
        inTransaction = running;
    }

    @Override
    public boolean abortAfterSection() {
        return leg == Leg.ABORTING;
    }

    @Override
    public void reached(String point) {
        // The sweep injects limit traps only.
    }

    @Override
    public Meter newMeter() {
        return new Swept(this);
    }

    /// Counts a charge of `limit`, and returns whether to trap there.
    private boolean told(TrapKind limit) {
        if (!on || leg == Leg.ABORTING || (leg == Leg.TRANSACTIONAL && !inTransaction)) {
            return false;
        }
        var ordinal = counts.merge(limit, 1, Integer::sum);
        if (injection == null) {
            if (!isByteLimit(limit) || recordsSizes) {
                record(limit, ordinal);
            }
            return false;
        }
        if (limit == injection.limit() && ordinal == injection.ordinal()) {
            injectedAt = siteOfCharge(limit);
            return true;
        }
        return false;
    }

    /// Returns whether `limit` is charged by nearly every allocation, as the VM size and the allocation budget are.
    private static boolean isByteLimit(TrapKind limit) {
        return limit == TrapKind.VM_SIZE_EXCEEDED || limit == TrapKind.ALLOCATION_BUDGET_EXCEEDED;
    }

    /// Records the charge `ordinal` of `limit` at its site, as the site's first charge or its last.
    private void record(TrapKind limit, int ordinal) {
        sites.merge(
                new Key(limit, siteOfCharge(limit)),
                new Charges(ordinal, ordinal),
                (seen, _) -> new Charges(seen.first(), ordinal));
    }

    /// Returns the injections of every `every`-th site the first run recorded, by limit, class, method and bytecode
    /// index, from the first: the site's first charge, and its last when it was charged more than once (plan
    /// refinement 8).
    List<Injection> injections(int every) {
        var recorded = sites.entrySet().stream()
                .sorted(Map.Entry.comparingByKey(Key.ORDER))
                .toList();
        var injections = new ArrayList<Injection>();
        for (var index = 0; index < recorded.size(); index += every) {
            var key = recorded.get(index).getKey();
            var charges = recorded.get(index).getValue();
            injections.add(new Injection(key.limit(), key.site(), charges.first()));
            if (charges.last() != charges.first()) {
                injections.add(new Injection(key.limit(), key.site(), charges.last()));
            }
        }
        return injections;
    }

    /// Returns the injection of this rerun, `null` in a first run or an aborting one.
    @Nullable
    Injection injection() {
        return injection;
    }

    /// Returns the site where the rerun injected its trap, `null` if the run never reached its ordinal.
    @Nullable
    Site injectedAt() {
        return injectedAt;
    }

    /// Checks that `vm`, the VM a rerun ended in, still runs: with this hook off and limits off, a host call into each
    /// module that exports a function without parameters ([VmInvariants#probeFunctions(Vm)]) returns or traps with
    /// anything but a limit's trap, and the VM keeps its invariants afterwards. Returns the problems found.
    List<String> probe(Vm vm) {
        on = false;
        vm.setLimits(ResourceLimits.NONE);
        var problems = new ArrayList<String>();
        VmInvariants.probeFunctions(vm).forEach((module, function) -> {
            try {
                vm.call(module, function);
            } catch (ScriptTrap trap) {
                if (LIMITS.contains(trap.kind())) {
                    problems.add(module + "." + function + " trapped with limits off: " + trap.getMessage());
                }
            }
        });
        VmInvariants.check(vm);
        return problems;
    }

    /// Returns the site of the charge of `limit` being reported, from the meter's frames down: the stack is walked
    /// only as far as the site, since a charge of a deep recursion lies thousands of frames above the host's. A
    /// growth of the VM size below no script code has the site [#HOST_CODE], a charge the scheduler makes itself
    /// the site [#TICK]; any other charge must have script code below it.
    private static Site siteOfCharge(TrapKind limit) {
        return WALKER.walk(frames -> {
            var hostEntry = false;
            var below = frames.dropWhile(frame -> !isMeter(frame)).iterator();
            while (below.hasNext()) {
                var frame = below.next();
                if (isMeter(frame)) {
                    hostEntry |= frame.getMethodName().equals("enterHost");
                } else if (hostEntry) {
                    return HOST_ENTRY;
                } else if (frame.getDeclaringClass() == Scheduler.class
                        && TICK_CHARGES.contains(frame.getMethodName())) {
                    return TICK;
                } else if (frame.getDeclaringClass().getClassLoader() instanceof ScriptClassLoader) {
                    return new Site(frame.getClassName(), frame.getMethodName(), frame.getByteCodeIndex());
                }
            }
            if (limit == TrapKind.VM_SIZE_EXCEEDED) {
                return HOST_CODE;
            }
            throw new AssertionError("a charge below no script code");
        });
    }

    private static boolean isMeter(StackWalker.StackFrame frame) {
        return Meter.class.isAssignableFrom(frame.getDeclaringClass());
    }

    /// The meter of a VM of a sweep's run. Before each charge of the budget and each addition to the depth, it
    /// tells the sweep, and when told to trap, forces the condition of the meter's own check, which then raises the
    /// trap as a real one: an exhausted share, or a depth past any limit. An unlimited call depth stays one frame
    /// short of the largest, so that a depth can pass it.
    private static final class Swept extends Meter {

        private final LimitSweep sweep;

        Swept(LimitSweep sweep) {
            this.sweep = sweep;
        }

        @Override
        public void setLimits(long executionBudget, int callDepth, long maxVmSize) {
            super.setLimits(
                    executionBudget,
                    Math.min(callDepth, Integer.MAX_VALUE - 1),
                    Math.min(maxVmSize, Long.MAX_VALUE - 1));
        }

        @Override
        public void grow(long bytes) {
            // A growth while the maximum is suspended, in the first phase of a restore or a reload, cannot trap.
            if (bytes > 0 && !sizeCapSuspended() && sweep.told(TrapKind.VM_SIZE_EXCEEDED)) {
                super.grow(Long.MAX_VALUE - size());
            }
            super.grow(bytes);
        }

        @Override
        public void allocate(long amount) {
            if (amount > 0 && sweep.told(TrapKind.ALLOCATION_BUDGET_EXCEEDED)) {
                super.allocate(bytesLeft());
            }
            super.allocate(amount);
        }

        @Override
        public void enter(int weight, int depthWeight) {
            if (weight > 0 && sweep.told(TrapKind.EXECUTION_BUDGET_EXCEEDED)) {
                exhaust();
            } else if (sweep.told(TrapKind.CALL_DEPTH_EXCEEDED)) {
                restoreDepth(Integer.MAX_VALUE - depthWeight);
            }
            super.enter(weight, depthWeight);
        }

        @Override
        public void charge(int weight) {
            if (weight > 0 && sweep.told(TrapKind.EXECUTION_BUDGET_EXCEEDED)) {
                exhaust();
            }
            super.charge(weight);
        }

        @Override
        public int chunk(int previous, int weight) {
            if (weight > 0 && sweep.told(TrapKind.EXECUTION_BUDGET_EXCEEDED)) {
                exhaust();
            }
            return super.chunk(previous, weight);
        }

        @Override
        public void chargeIterations(long iterations, int weight) {
            if (iterations > 0 && weight > 0 && sweep.told(TrapKind.EXECUTION_BUDGET_EXCEEDED)) {
                exhaust();
            }
            super.chargeIterations(iterations, weight);
        }

        @Override
        public int enterHost() {
            if (!sweep.told(TrapKind.CALL_DEPTH_EXCEEDED)) {
                return super.enterHost();
            }
            var found = depth();
            restoreDepth(Integer.MAX_VALUE - 1);
            try {
                return super.enterHost();
            } finally {
                // The entry traps, and a host entry that traps changes nothing.
                restoreDepth(found);
            }
        }

        /// Spends the steps left in the share, so that the next charge traps.
        private void exhaust() {
            var left = stepsLeft();
            if (left > 0) {
                super.chargeIterations(left, 1);
            }
        }
    }

    /// Which charges a hook counts: all of a run's, or, in the transactional leg, those inside its transactions, or
    /// none, when the host aborts each transaction.
    enum Leg {
        PLAIN,
        TRANSACTIONAL,
        ABORTING
    }

    /// A trap injected at the `ordinal`-th charge of `limit`, counted from 1, which the first run saw at `site`.
    record Injection(TrapKind limit, Site site, int ordinal) {}

    /// Where a charge happens: a class of script code, one of its methods and a bytecode index in it.
    record Site(String className, String method, int bytecodeIndex) {

        @Override
        public String toString() {
            return bytecodeIndex < 0 ? className : className + "." + method + "@" + bytecodeIndex;
        }
    }

    /// A site's first and last charge of a limit, in the first run.
    private record Charges(int first, int last) {}

    private record Key(TrapKind limit, Site site) {

        /// The order of sampling: by limit, then class, method and bytecode index.
        static final Comparator<Key> ORDER = Comparator.comparing(Key::limit)
                .thenComparing(key -> key.site().className())
                .thenComparing(key -> key.site().method())
                .thenComparingInt(key -> key.site().bytecodeIndex());
    }
}
