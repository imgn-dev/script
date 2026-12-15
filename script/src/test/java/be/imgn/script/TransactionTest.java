package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import be.imgn.script.internal.runtime.VmInvariants;
import be.imgn.script.internal.runtime.support.RuntimeHooks;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.function.IntUnaryOperator;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.EnumSource;

/// Transactional calls (milestone 8 design 10, TX9): a transaction commits every write its action makes, or rolls
/// the VM's state back to what it was when it began. After each rollback the VM saves the bytes it saved before the
/// transaction and keeps [VmInvariants], its counts those a recount gives. The cases attack the soundness argument
/// (TX5): state reachable only through a registry, a subscription made by the action that holds state, aliasing
/// through every kind of holder, counts left dirty, and a seeded run over all of it.
@ParameterizedClass
@EnumSource(Metering.class)
class TransactionTest {

    private static final String BETWEEN_CALLS = "a transaction can start only between calls";

    private static final String LOCKED = "the VM's modules and definitions cannot change during a transaction";

    private static final String LIMITS_LOCKED = "the VM's limits cannot change during a transaction";

    private static final String NO_SAVE = "the VM cannot be saved during a transaction";

    private static final int SEEDS = 20;

    private static final int STEPS_PER_SEED = 200;

    private static final int LONGEST_SEQUENCE = 15;

    /// The largest execution budget a seeded budget trap is given, in steps.
    private static final int LARGEST_BUDGET = 3000;

    /// The number of kinds of operations of [#WORLD]'s `op`.
    private static final int OPERATIONS = 18;

    /// A module whose `op(kind, a, b)` makes one change of a kind: lists, maps and lists of lists sharing their
    /// collections, lambdas and subscriptions capturing them, handlers storing what they capture into variables,
    /// cancellations, raises, the generator, a host variable, a saved host array, and callbacks Java keeps. `crash`
    /// calls the host's `fail`, which throws, while a local holds a list.
    private static final String WORLD = """
            var lists: List<List<i32>> = [[1], [2, 3]];
            var groups: Map<i32, List<i32>> = [0: [5]];
            var flat = [0];
            var held: List<i32> = [];
            var fns: List<fn() -> i32> = [];
            var subs: List<Subscription> = [];
            var heard = 0;
            fn pick(n: i32, length: i32) -> i32 {
                if length == 0 {
                    return 0;
                }
                return n % length;
            }
            fn subscribeTo(captured: List<i32>) -> Subscription {
                return events.tick.subscribe(fn(dt: f32) {
                    held = captured;
                    heard += captured.length;
                });
            }
            fn stash(captured: List<i32>) {
                host.stash.keep(fn() {
                    flat = captured;
                    flat.add(heard);
                });
            }
            export fn op(kind: i32, a: i32, b: i32) {
                if kind == 0 {
                    flat.add(a);
                } else if kind == 1 {
                    lists.add(flat);
                } else if kind == 2 {
                    if lists.length > 0 {
                        lists[pick(a, lists.length)].add(b);
                    }
                } else if kind == 3 {
                    groups[a % 4] = flat;
                } else if kind == 4 {
                    let key = a % 4;
                    if groups.contains(key) {
                        groups[key].add(b);
                    }
                } else if kind == 5 {
                    let captured = lists;
                    fns.add(fn() => captured.length + flat.length);
                } else if kind == 6 {
                    subs.add(subscribeTo(flat));
                } else if kind == 7 {
                    if subs.length > 0 {
                        subs[pick(a, subs.length)].cancel();
                    }
                } else if kind == 8 {
                    events.tick.raise(1.0);
                } else if kind == 9 {
                    held.add(a);
                } else if kind == 10 {
                    if fns.length > 0 {
                        heard += fns[pick(a, fns.length)]();
                    }
                } else if kind == 11 {
                    if lists.length > 1 {
                        lists.removeAt(pick(a, lists.length));
                    }
                } else if kind == 12 {
                    heard += random.range(1, 6);
                } else if kind == 13 {
                    flat = held;
                } else if kind == 14 {
                    gold += a;
                    cells[pick(a, cells.length)] = b;
                } else if kind == 15 {
                    stash(flat);
                } else if kind == 16 {
                    groups.remove(a % 4);
                } else {
                    lists[pick(a, lists.length)] = held;
                }
            }
            export fn crash(fatal: i32) {
                let local = flat;
                fail(fatal);
                print("${local.length}");
            }
            """;

    private final Metering metering;

    private final Engine engine;

    private final List<String> printed = new ArrayList<>();

    TransactionTest(Metering metering) {
        this.metering = metering;
        this.engine = metering.builder()
                .declareEvent("tick", ScriptType.F32)
                .declareClass(TransactionFixtures.Action.class)
                .declareClass(TransactionFixtures.Stash.class)
                .declareHostArray("cells", ScriptType.I32)
                .saveHostArray("cells")
                .declareHostArray("scratch", ScriptType.I32)
                .build();
    }

    // The registry and the action's subscriptions.

    /// The list a handler captures is reachable only through the registry. During the action the handler stores it
    /// into a module variable, the script cancels the subscription, which drops the handler's holder, and appends
    /// to the list through the variable: the list must be copied, since the rolled-back handler holds it again
    /// (R1-B5). A transaction that did not hold the subscriptions' handlers would let the append change the
    /// captured list in place.
    @Test
    void aCancelledHandlersCaptureIsNotChangedInPlace() {
        var vm = newVm();
        vm.load(Source.of("m.script", """
                var kept: List<i32> = [];
                fn listen() -> Subscription {
                    let items = [1, 2, 3];
                    return events.tick.subscribe(fn(dt: f32) {
                        kept = items;
                        print("items ${items.length}");
                    });
                }
                var sub = listen();
                export fn mutate() {
                    events.tick.raise(1.0);
                    sub.cancel();
                    kept.add(4);
                    let zero = kept.length - kept.length;
                    print("${1 / zero}");
                }
                export fn raise() { events.tick.raise(2.0); }
                """));
        var before = vm.save();

        var trap = catchThrowable(() -> vm.transaction(() -> vm.call("m", "mutate")));

        assertThat(trap).isInstanceOf(ScriptTrap.class);
        assertRolledBack(vm, before);
        printed.clear();
        vm.call("m", "raise");
        assertThat(printed).containsExactly("items 3");
    }

    /// A lambda the action subscribes captures a collection that existed before. After the rollback the
    /// subscription is gone and its handler released, so the collection has its one holder again and changes in
    /// place, without a copy (R2-S6).
    @Test
    void aRolledBackSubscriptionReleasesWhatItHolds() {
        var vm = newVm();
        vm.load(Source.of("m.script", """
                var data = [1, 2, 3];
                export fn listen() { let d = data; events.tick.subscribe(fn(dt: f32) => print("${d.length}")); }
                export fn grow() { data.add(4); }
                """));
        var before = vm.save();

        var thrown = catchThrowable(() -> vm.transaction(() -> {
            vm.call("m", "listen");
            throw new IllegalStateException("the host gives up");
        }));

        assertThat(thrown).hasMessage("the host gives up");
        assertRolledBack(vm, before);
        assertThat(copiesDuring(() -> vm.call("m", "grow"))).isZero();
        printed.clear();
        vm.raise("tick", 1f);
        assertThat(printed).isEmpty();
    }

    /// A subscription the action cancels is active again after the rollback, and holds its handler.
    @Test
    void aCancelledSubscriptionIsRestored() {
        var vm = newVm();
        vm.load(Source.of("m.script", """
                var data = [7];
                fn listen() -> Subscription {
                    let d = data;
                    return events.tick.subscribe(fn(dt: f32) => print("${d}"));
                }
                var sub = listen();
                export fn stop() { sub.cancel(); data.add(8); }
                """));
        var before = vm.save();

        assertThatThrownBy(() -> vm.transaction(() -> {
                    vm.call("m", "stop");
                    throw new IllegalStateException("no");
                }))
                .hasMessage("no");

        assertRolledBack(vm, before);
        printed.clear();
        vm.raise("tick", 1f);
        assertThat(printed).containsExactly("[7]");
    }

    // Fault isolation (TX8).

    /// A module disabled and another enabled inside an action that rolls back: the rollback changes neither, and a
    /// raise follows the modules disabled now (R2-S7).
    @Test
    void aRollbackKeepsTheModulesDisabledDuringTheAction() {
        var vm = newVm();
        vm.load(Source.of("a.script", "on tick(dt) { print(\"a\"); }"));
        vm.load(Source.of("b.script", "on tick(dt) { print(\"b\"); }"));
        vm.disableModule("b");

        assertThatThrownBy(() -> vm.transaction(() -> {
                    vm.disableModule("a");
                    vm.enableModule("b");
                    throw new IllegalStateException("no");
                }))
                .hasMessage("no");
        vm.raise("tick", 1f);

        assertThat(vm.isModuleEnabled("a")).isFalse();
        assertThat(vm.isModuleEnabled("b")).isTrue();
        assertThat(printed).containsExactly("b");
        VmInvariants.check(vm);
    }

    /// A trap inside an action that rolls back is still counted: counts are diagnostics, not state (TX8, P1-M8).
    @Test
    void aTrapInsideARolledBackActionIsStillCounted() {
        var vm = newVm();
        vm.load(Source.of("m.script", "var n = 0;\nexport fn boom() -> i32 { n += 1; return 1 / 0; }"));

        assertThatThrownBy(() -> vm.transaction(() -> vm.call("m", "boom"))).isInstanceOf(ScriptTrap.class);

        assertThat(vm.faultCount("m")).isEqualTo(1);
        VmInvariants.check(vm);
    }

    /// An action raising twice is a host entry's direct raise, so each raise grants shares: one module exhausting
    /// its share in each raise, the others running in both on fresh shares. The action catching the raise's trap
    /// commits; letting it leave rolls the VM back (RT-S3).
    @Test
    void anActionsRaisesGrantShares() {
        assumeTrue(metering == Metering.METERED, "shares exist in a metered engine only");
        var vm = engine.newVm(printed::add);
        vm.setLimits(ResourceLimits.DEFAULT.withExecutionBudget(20_000));
        vm.load(Source.of("greedy.script", "on tick(dt) { while true {} }"));
        vm.load(Source.of("calm.script", """
                var count = 0;
                on tick(dt) {
                    var i = 0;
                    while i < 3000 {
                        i += 1;
                    }
                    count += 1;
                }
                export fn runs() -> i32 { return count; }
                """));

        vm.transaction(() -> {
            for (var raise = 0; raise < 2; raise++) {
                var trap = catchThrowable(() -> vm.raise("tick", 1f));
                assertThat(trap).isInstanceOf(ScriptTrap.class);
            }
        });

        assertThat((Integer) vm.call("calm", "runs")).isEqualTo(2);
        assertThat(vm.faultCount("greedy")).isEqualTo(2);
        assertThat(vm.faultCount("calm")).isZero();
        var before = vm.save();
        assertThatThrownBy(() -> vm.transaction(() -> vm.raise("tick", 1f))).isInstanceOf(ScriptTrap.class);
        assertRolledBack(vm, before);
        assertThat((Integer) vm.call("calm", "runs")).isEqualTo(2);
    }

    // Aliasing through every kind of holder.

    /// The action changes collections shared between variables, collections of collections, captures,
    /// subscriptions and global definitions, and a callback Java keeps and calls; the rollback puts every one back.
    @Test
    void aliasesThroughEveryHolderAreRestored() {
        var vm = newVm();
        var stash = new TransactionFixtures.Stash();
        defineHost(vm, stash);
        vm.load(Source.of("world.script", WORLD));
        for (var kind = 0; kind < OPERATIONS; kind++) {
            vm.call("world", "op", kind, kind + 1, kind + 2);
        }
        var before = vm.save();
        var kept = stash.size();

        var thrown = catchThrowable(() -> vm.transaction(() -> {
            for (var round = 0; round < 3; round++) {
                for (var kind = 0; kind < OPERATIONS; kind++) {
                    vm.call("world", "op", kind, round, kind);
                }
                for (var index = 0; index < stash.size(); index++) {
                    stash.run(index);
                }
            }
            throw new IllegalStateException("roll back");
        }));

        assertThat(thrown).hasMessage("roll back");
        stash.trim(kept);
        assertRolledBack(vm, before);
    }

    // Host arrays: opted into saves and not (TX3).

    @Test
    void anOptedInHostArrayIsRestoredAndAnotherIsNot() {
        var vm = newVm();
        var cells = new int[] {1, 2, 3, 4};
        var scratch = new int[] {1, 2, 3, 4};
        vm.hostArray("cells").bind(4, cells);
        vm.hostArray("scratch").bind(4, scratch);
        vm.load(Source.of("m.script", "export fn write() { cells[1] = 20; scratch[1] = 20; }"));
        var before = vm.save();

        assertThatThrownBy(() -> vm.transaction(() -> {
                    vm.call("m", "write");
                    cells[2] = 30;
                    scratch[2] = 30;
                    throw new IllegalStateException("no");
                }))
                .hasMessage("no");

        assertRolledBack(vm, before);
        assertThat(cells).containsExactly(1, 2, 3, 4);
        assertThat(scratch).containsExactly(1, 20, 30, 4);
    }

    // Commit.

    /// A committed action keeps every write: the VM saves what a VM that made the same calls without a
    /// transaction saves.
    @Test
    void aCommitKeepsEveryWrite() {
        var plain = newVm();
        var transactional = newVm();
        var plainStash = new TransactionFixtures.Stash();
        var stash = new TransactionFixtures.Stash();
        defineHost(plain, plainStash);
        defineHost(transactional, stash);
        plain.load(Source.of("world.script", WORLD));
        transactional.load(Source.of("world.script", WORLD));

        for (var kind = 0; kind < OPERATIONS; kind++) {
            var operation = kind;
            plain.call("world", "op", operation, 2, 3);
            transactional.transaction(() -> transactional.call("world", "op", operation, 2, 3));
        }

        assertThat(transactional.save()).isEqualTo(plain.save());
        VmInvariants.check(transactional);
    }

    // The refusals of TX2.

    @Test
    void theActionCannotChangeModulesDefinitionsOrLimits() {
        var vm = newVm();
        var compiled = engine.compile(Source.of("other.script", "var x = 1;"), vm.definitions());
        vm.load(Source.of("m.script", "export fn f() -> i32 { return 1; }"));
        var refusals = new ArrayList<String>();

        vm.transaction(() -> {
            refusals.add(refusal(() -> vm.load(Source.of("late.script", "var y = 2;"))));
            refusals.add(refusal(() -> vm.install(compiled)));
            refusals.add(
                    refusal(() -> vm.reload(List.of(Source.of("m.script", "export fn f() -> i32 { return 2; }")))));
            refusals.add(refusal(() -> vm.defineVariable("gold", ScriptType.I32, 1)));
            refusals.add(refusal(() -> vm.defineConstant("max", ScriptType.I32, 1)));
            refusals.add(refusal(() -> vm.defineFunction("roll", IntUnaryOperator.class, sides -> sides)));
            refusals.add(refusal(() -> vm.hostArray("cells").bind(1, new int[] {1})));
            refusals.add(refusal(() -> vm.permitReplacement("gold", "m")));
        });

        assertThat(refusals).containsOnly(LOCKED);
        assertThat(refusal(() -> vm.transaction(() -> vm.setLimits(ResourceLimits.NONE))))
                .isEqualTo(LIMITS_LOCKED);
        assertThat(refusal(() -> vm.transaction(vm::save))).isEqualTo(NO_SAVE);
        assertThat(refusal(() -> vm.transaction(() -> vm.transaction(() -> {}))))
                .isEqualTo(BETWEEN_CALLS);
        var save = SavedVm.parse(vm.save());
        assertThat(refusal(() -> vm.transaction(() -> vm.restore(save, List.of()))))
                .isEqualTo(LOCKED);
        VmInvariants.check(vm);
    }

    /// A host function the action's calls reach, and a trap listener, are refused the same; a transaction from a
    /// host function, during a call, cannot start.
    @Test
    void hostCodeInsideTheActionIsRefusedToo() {
        var vm = newVm();
        var refusals = new ArrayList<String>();
        vm.defineFunction("probe", IntUnaryOperator.class, kind -> {
            switch (kind) {
                case 0 -> refusals.add(refusal(() -> vm.setLimits(ResourceLimits.NONE)));
                case 1 -> refusals.add(refusal(() -> vm.save()));
                case 2 -> refusals.add(refusal(() -> vm.defineVariable("gold", ScriptType.I32, 1)));
                default -> refusals.add(refusal(() -> vm.transaction(() -> {})));
            }
            return kind;
        });
        vm.load(Source.of("m.script", """
                export fn probeAll() { probe(0); probe(1); probe(2); probe(3); }
                on tick(dt: f32) { let zero = probe(0) - probe(0); print("${1 / zero}"); }
                """));
        vm.setEventTrapListener((_, _) -> refusals.add(refusal(() -> vm.setLimits(ResourceLimits.NONE))));

        vm.transaction(() -> {
            vm.call("m", "probeAll");
            vm.raise("tick", 1f);
        });
        vm.evaluate("probe(3)");

        assertThat(refusals)
                .containsExactly(
                        LIMITS_LOCKED,
                        NO_SAVE,
                        LOCKED,
                        BETWEEN_CALLS,
                        LIMITS_LOCKED,
                        LIMITS_LOCKED,
                        LIMITS_LOCKED,
                        BETWEEN_CALLS);
    }

    /// The limits cannot change during a reload or a restore either, each refusal naming its own cause; their
    /// refusals of definitions keep their message.
    @Test
    void limitsCannotChangeDuringAReloadOrARestore() {
        var vm = newVm();
        var refusals = new ArrayList<String>();
        IntUnaryOperator probe = kind -> {
            refusals.add(refusal(() -> vm.setLimits(ResourceLimits.NONE)));
            return kind;
        };
        vm.defineFunction("probe", IntUnaryOperator.class, probe);
        vm.load(Source.of("m.script", "var a = 1;"));
        vm.reload(List.of(Source.of("m.script", "var a = 1;\nvar b = probe(2);")));
        var save = SavedVm.parse(vm.save());
        var target = newVm();
        target.defineFunction("probe", IntUnaryOperator.class, kind -> {
            refusals.add(refusal(() -> target.setLimits(ResourceLimits.NONE)));
            return kind;
        });
        var modules = engine.compileAll(
                List.of(Source.of("m.script", "var a = 1;\nvar b = probe(2);\nvar c = probe(3);")),
                target.definitions());
        target.restore(save, modules);

        assertThat(refusals)
                .containsExactly(
                        "the VM's limits cannot change during a reload",
                        "the VM's limits cannot change during a restore");
    }

    // Failures of the rollback and dirty counts.

    @Test
    void aRollbackThatThrowsLeavesTheVmUnusable() {
        var vm = newVm();
        vm.load(Source.of("m.script", "var a = [1];\nexport fn add() { a.add(2); }"));
        RuntimeHooks.install(point -> {
            if (point.equals(RuntimeHooks.TRANSACTION_ROLLBACK)) {
                throw new IllegalStateException("rollback broken");
            }
        });
        Throwable thrown;
        try {
            thrown = catchThrowable(() -> vm.transaction(() -> {
                vm.call("m", "add");
                throw new IllegalArgumentException("action failed");
            }));
        } finally {
            RuntimeHooks.remove();
        }

        assertThat(thrown).hasMessage("rollback broken");
        assertThatThrownBy(() -> vm.call("m", "add"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("this VM's transaction rollback failed; create a new VM");
    }

    /// An `Error` that crossed script frames leaves the counts dirty: the rollback recounts them instead of
    /// releasing into them. Clean counts are released into, and not recounted (R1-S9).
    @Test
    void dirtyCountsAreRecountedAndCleanOnesReleased() {
        var vm = newVm();
        vm.defineFunction("boom", IntUnaryOperator.class, fatal -> {
            if (fatal != 0) {
                throw new InjectedError();
            }
            return fatal;
        });
        vm.load(Source.of("m.script", """
                var a = [1];
                export fn crash(fatal: i32) { let held = a; a.add(boom(fatal)); print("${held.length}"); }
                """));
        var before = vm.save();

        var dirtyReleases = releasesInRollback(vm, 1);
        assertRolledBack(vm, before);
        var cleanReleases = releasesInRollback(vm, 0);
        assertRolledBack(vm, before);

        assertThat(dirtyReleases).isZero();
        assertThat(cleanReleases).isPositive();
    }

    /// Runs `crash(fatal)` in a transaction that rolls back, and returns the releases its rollback made.
    private int releasesInRollback(Vm vm, int fatal) {
        var releases = new int[1];
        var rollingBack = new boolean[1];
        RuntimeHooks.install(point -> {
            if (point.equals(RuntimeHooks.TRANSACTION_ROLLBACK)) {
                rollingBack[0] = true;
            } else if (rollingBack[0] && point.equals(RuntimeHooks.RELEASE)) {
                releases[0]++;
            }
        });
        try {
            var thrown = catchThrowable(() -> vm.transaction(() -> {
                vm.call("m", "crash", fatal);
                throw new IllegalStateException("roll back");
            }));
            assertThat(thrown).isInstanceOfAny(InjectedError.class, IllegalStateException.class);
            assertThat(VmInvariants.countsDirty(vm)).isFalse();
        } finally {
            RuntimeHooks.remove();
        }
        return releases[0];
    }

    // The seeded run.

    /// 20 seeds × 200 operations on [#WORLD], cut into sequences each run in its own transaction, which commits or
    /// is rolled back: by the host's exception after a seeded prefix, by a host function's exception or `Error` at
    /// a seeded operation, and in a metered engine by a budget trap at a seeded charge. After each rollback the VM
    /// saves the bytes it saved before and keeps its invariants; at the end it saves what a VM that ran only the
    /// committed sequences, without transactions, saves.
    @Test
    void seededSequencesRollBackExactly() {
        for (var seed = 0; seed < SEEDS; seed++) {
            new SeededRun(seed).run();
        }
    }

    // Helpers.

    private Vm newVm() {
        var vm = engine.newVm(printed::add);
        if (metering == Metering.METERED) {
            vm.setLimits(ResourceLimits.NONE);
        }
        return vm;
    }

    /// Defines on `vm` what [#WORLD] uses of the host: the stash, a host variable, the host function `fail`, which
    /// throws an exception for 1 and an `Error` for 2, and binds the host array `cells`.
    private static void defineHost(Vm vm, TransactionFixtures.Stash stash) {
        vm.defineReadOnlyVariable("host.stash", ScriptType.of(TransactionFixtures.Stash.class), stash);
        vm.defineVariable("gold", ScriptType.I32, 0);
        vm.defineFunction("fail", IntUnaryOperator.class, failure -> {
            if (failure == 1) {
                throw new IllegalArgumentException("the host function fails");
            }
            if (failure == 2) {
                throw new InjectedError();
            }
            return failure;
        });
        if (vm.hostArray("cells").length() == 0) {
            vm.hostArray("cells").bind(4, new int[4]);
        }
    }

    /// Checks that `vm` saves `before`, keeps its invariants and has exact counts.
    private static void assertRolledBack(Vm vm, byte[] before) {
        var after = vm.save();
        assertThat(after)
                .as("the save after the rollback differs at byte %d", Arrays.mismatch(before, after))
                .isEqualTo(before);
        VmInvariants.check(vm);
        assertThat(VmInvariants.countsDirty(vm)).isFalse();
    }

    /// Returns the copies of storages `call` makes.
    private static int copiesDuring(Runnable call) {
        var copies = new int[1];
        RuntimeHooks.install(point -> {
            if (point.equals(RuntimeHooks.COPY)) {
                copies[0]++;
            }
        });
        try {
            call.run();
        } finally {
            RuntimeHooks.remove();
        }
        return copies[0];
    }

    /// Returns the message of the [IllegalStateException] `call` throws, or a text saying it threw none.
    private static String refusal(ThrowingCallable call) {
        var thrown = catchThrowable(call);
        if (thrown instanceof IllegalStateException refused) {
            return String.valueOf(refused.getMessage());
        }
        return "not refused: " + thrown;
    }

    /// The `Error` a host function throws, which crosses script frames without their cleanup.
    private static final class InjectedError extends Error {

        private static final long serialVersionUID = 1L;

        InjectedError() {
            super("injected");
        }
    }

    /// One seed's run: the transactional VM and the reference VM, which runs only what committed.
    private final class SeededRun {

        private final int seed;
        private final Random random;
        private final Vm vm = newVm();
        private final Vm reference = newVm();
        private final TransactionFixtures.Stash stash = new TransactionFixtures.Stash();
        private final TransactionFixtures.Stash referenceStash = new TransactionFixtures.Stash();
        private final int[] cells = new int[4];
        private final int[] referenceCells = new int[4];

        SeededRun(int seed) {
            this.seed = seed;
            this.random = new Random(seed);
            defineHost(vm, stash);
            defineHost(reference, referenceStash);
            vm.hostArray("cells").bind(cells.length, cells);
            reference.hostArray("cells").bind(referenceCells.length, referenceCells);
            vm.load(Source.of("world.script", WORLD));
            reference.load(Source.of("world.script", WORLD));
        }

        void run() {
            var done = 0;
            while (done < STEPS_PER_SEED) {
                var length = Math.min(1 + random.nextInt(LONGEST_SEQUENCE), STEPS_PER_SEED - done);
                runSequence(sequence(length));
                done += length;
            }
            assertThat(vm.save()).as("seed %d: the end state", seed).isEqualTo(reference.save());
            VmInvariants.check(vm);
            VmInvariants.check(reference);
        }

        private List<int[]> sequence(int length) {
            var operations = new ArrayList<int[]>();
            for (var index = 0; index < length; index++) {
                operations.add(new int[] {random.nextInt(OPERATIONS), random.nextInt(8), random.nextInt(100)});
            }
            return operations;
        }

        /// Runs `operations` in a transaction that may be cut: after a prefix, by the host, by a host function's
        /// exception or `Error`, or by a budget trap; replays them on the reference VM if it committed.
        private void runSequence(List<int[]> operations) {
            var failure = random.nextInt(5);
            var cut = random.nextInt(operations.size() + 1);
            var budgeted = metering == Metering.METERED && failure == 4;
            if (budgeted) {
                vm.setLimits(ResourceLimits.NONE.withExecutionBudget(1 + random.nextInt(LARGEST_BUDGET)));
            }
            var before = vm.save();
            var kept = stash.size();
            var thrown = catchThrowable(() -> vm.transaction(() -> {
                for (var index = 0; index < operations.size(); index++) {
                    if (index == cut && failure < 3) {
                        fail(failure);
                    }
                    apply(vm, stash, operations.get(index));
                }
            }));
            if (budgeted) {
                vm.setLimits(ResourceLimits.NONE);
            }
            if (thrown == null) {
                operations.forEach(operation -> apply(reference, referenceStash, operation));
                return;
            }
            stash.trim(kept);
            assertThat(vm.save())
                    .as("seed %d: the save after a rollback by %s", seed, thrown)
                    .isEqualTo(before);
            VmInvariants.check(vm);
            assertThat(VmInvariants.countsDirty(vm)).isFalse();
        }

        /// Cuts the transaction: the host throws, or a script call reaches a host function that throws an
        /// exception or an `Error`.
        private void fail(int failure) {
            if (failure == 0) {
                throw new IllegalStateException("the host gives up");
            }
            vm.call("world", "crash", failure);
        }

        private void apply(Vm target, TransactionFixtures.Stash targetStash, int[] operation) {
            target.call("world", "op", operation[0], operation[1], operation[2]);
            if (operation[1] == 0 && targetStash.size() > 0) {
                targetStash.run(operation[2] % targetStash.size());
            }
            if (operation[1] == 1) {
                var array = target == vm ? cells : referenceCells;
                array[operation[2] % array.length] = operation[2];
            }
        }
    }
}
