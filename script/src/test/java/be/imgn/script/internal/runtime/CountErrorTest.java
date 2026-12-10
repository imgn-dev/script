package be.imgn.script.internal.runtime;

import static be.imgn.script.internal.runtime.ColumnStorageTest.INTEGERS;
import static be.imgn.script.internal.runtime.ColumnStorageTest.LISTS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.Engine;
import be.imgn.script.ScriptTrap;
import be.imgn.script.Source;
import be.imgn.script.TrapKind;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.PinStack;
import be.imgn.script.internal.runtime.support.ReferenceCell;
import be.imgn.script.internal.runtime.support.ReturnRegisters;
import be.imgn.script.internal.runtime.support.RuntimeHooks;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import java.util.function.IntUnaryOperator;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/// A JVM `Error` at any call or allocation of the runtime's counting sequences leaves storages consistent and counts
/// too high, never too low (milestone 5 design 2.3, R8); the host entries mark such counts dirty, and the next
/// outermost entry recounts them (design 8.6).
///
/// Each sequence runs once to count the hook points it reaches, then once per point with an [InjectedError] thrown
/// there through [RuntimeHooks]. After each, the pin stack is unwound as a host entry does, the counts are checked
/// never too low, then recounted and checked exact.
class CountErrorTest {

    private static final int THROWABLES = 4;

    private int entriesRun;
    private IntConsumer nestedEntry = _ -> {};

    @Test
    void anErrorInADetachLeavesCountsNeverTooLow() {
        checkEveryInjection(fixture -> {
            var storage = (ColumnStorage) fixture.list().get();
            if (storage != null && storage.isShared()) {
                var copy = storage.detach();
                fixture.list().set(copy);
                ColumnStorage.release(storage);
            }
        });
    }

    @Test
    void anErrorInAGrowthLeavesTheNewElementUnseen() {
        checkEveryInjection(fixture -> {
            var storage = fixture.ownList();
            storage.reserveSlot();
            storage.referenceColumn(0)[storage.length()] = ColumnStorage.retain(fixture.element());
            storage.appendSlot();
        });
    }

    @Test
    void anElementWrittenButNotPublishedIsNeutralisedByTheRecount() {
        var fixture = Fixture.create();
        var storage = fixture.ownList();
        var length = storage.length();
        storage.reserveSlot();
        storage.referenceColumn(0)[length] = ColumnStorage.retain(fixture.element());
        // An `Error` here, before `appendSlot`, leaves the element written but unseen.

        VmInvariants.checkState(fixture.state(true));
        VmCounts.recount(fixture.roots());

        assertThat(storage.length()).isEqualTo(length);
        assertThat(storage.referenceColumn(0)[length]).isNull();
        fixture.checkExact();
    }

    @Test
    void afterARecountAddDetachesTheEmptyStorageAndEmptyValuesStayEmpty() {
        var vm = Engine.create().newVm(_ -> {});
        vm.defineFunction("host.overflow", IntSupplier.class, CountErrorTest::overflow);
        vm.load(Source.of("empties.script", """
                var held: List<i32> = [];
                const NONE: List<i32> = [];
                export fn overflow() -> i32 { return host.overflow(); }
                export fn grow(n: i32) -> i32 {
                    held.add(n);
                    let fresh: List<i32> = [];
                    return held.length * 100 + fresh.length * 10 + NONE.length;
                }
                """));
        var overflow = vm.function("empties", "overflow", IntSupplier.class);
        var grow = vm.function("empties", "grow", IntUnaryOperator.class);

        assertThatThrownBy(overflow::getAsInt)
                .isInstanceOfSatisfying(
                        ScriptTrap.class, trap -> assertThat(trap.kind()).isEqualTo(TrapKind.CALL_DEPTH_EXCEEDED));
        assertThat(VmInvariants.countsDirty(vm)).isTrue();
        VmInvariants.check(vm);

        assertThat(grow.applyAsInt(1)).isEqualTo(100);
        assertThat(VmInvariants.countsDirty(vm)).isFalse();
        VmInvariants.check(vm);
        assertThat(grow.applyAsInt(2)).isEqualTo(200);
        VmInvariants.check(vm);
    }

    @Test
    void anErrorInACleanupHandlerLeavesCountsNeverTooLowUntilTheRecount() {
        var vm = Engine.create().newVm(_ -> {});
        vm.load(Source.of("cleanup.script", """
                var log = [1, 2];
                fn show(values: List<i32>, n: i32) -> i32 { return values.length + n; }
                export fn divide(n: i32) -> i32 {
                    var local = [n];
                    local.add(n);
                    return show(log, 10 / n) + local.length;
                }
                """));
        var divide = vm.function("cleanup", "divide", IntUnaryOperator.class);
        // The division traps before any release in the body: the first release is the cleanup handler's.
        RuntimeHooks.install(point -> {
            if (point.equals(RuntimeHooks.RELEASE)) {
                throw new InjectedError();
            }
        });
        try {
            assertThatThrownBy(() -> divide.applyAsInt(0)).isInstanceOf(InjectedError.class);
        } finally {
            RuntimeHooks.remove();
        }
        assertThat(VmInvariants.countsDirty(vm)).isTrue();
        VmInvariants.check(vm);

        assertThat(divide.applyAsInt(5)).isEqualTo(6);
        VmInvariants.check(vm);
    }

    /// An `Error` at each retain of a construction that stores borrowed collections, and of the field read and the
    /// binding that take them out again, leaves the counts never too low; the next call recounts them and runs.
    @Test
    void anErrorAtEachRetainOfAConstructionLeavesCountsNeverTooLow() {
        var vm = Engine.create().newVm(_ -> {});
        vm.load(Source.of("constructions.script", """
                struct Bag { items: List<i32>, tags: List<i32>, n: i32 }
                var log = [1, 2];
                var bags = [Bag { items: [], tags: [], n: 0 }];
                export fn store(n: i32) -> i32 {
                    let bag = Bag { items: log, tags: log, n: n };
                    bags.add(bag);
                    let items = bags[0].items;
                    let first = match bags.get(bags.length - 1) { Some(b) => b.tags.length, None => 0 };
                    return items.length + first + bag.n;
                }
                """));
        var store = vm.function("constructions", "store", IntUnaryOperator.class);
        var retains = new int[1];
        RuntimeHooks.install(point -> {
            if (point.equals(RuntimeHooks.RETAIN)) {
                retains[0]++;
            }
        });
        try {
            assertThat(store.applyAsInt(1)).isEqualTo(3);
        } finally {
            RuntimeHooks.remove();
        }
        VmInvariants.check(vm);

        for (var failing = 0; failing < retains[0]; failing++) {
            var reached = new int[1];
            var target = failing;
            RuntimeHooks.install(point -> {
                if (point.equals(RuntimeHooks.RETAIN) && reached[0]++ == target) {
                    throw new InjectedError();
                }
            });
            try {
                assertThatThrownBy(() -> store.applyAsInt(1)).isInstanceOf(InjectedError.class);
            } finally {
                RuntimeHooks.remove();
            }
            assertThat(VmInvariants.countsDirty(vm)).isTrue();
            VmInvariants.check(vm);
            assertThat(store.applyAsInt(1)).isEqualTo(3);
            VmInvariants.check(vm);
        }
        assertThat(retains[0]).isGreaterThanOrEqualTo(3);
    }

    /// An `Error` inside a loop that protects the module variable it iterates crosses the frames without unwinding
    /// the protection's count: the host entry pops the pin stack and marks the counts dirty, the next call recounts
    /// them, and its change of the list's length copies nothing.
    @Test
    void anErrorInsideAProtectedLoopLeavesCountsNeverTooLow() {
        var vm = Engine.create().newVm(_ -> {});
        vm.defineFunction("host.overflow", IntSupplier.class, CountErrorTest::overflow);
        vm.load(Source.of("loops.script", """
                var items = [1, 2, 3];
                fn grow() { items.add(0); }
                export fn overflowing() -> i32 {
                    var sum = 0;
                    for item in items {
                        grow();
                        sum += item + host.overflow();
                    }
                    return sum;
                }
                export fn change(n: i32) -> i32 {
                    items.add(n);
                    return items.length;
                }
                """));
        var overflowing = vm.function("loops", "overflowing", IntSupplier.class);
        var change = vm.function("loops", "change", IntUnaryOperator.class);

        assertThatThrownBy(overflowing::getAsInt)
                .isInstanceOfSatisfying(
                        ScriptTrap.class, trap -> assertThat(trap.kind()).isEqualTo(TrapKind.CALL_DEPTH_EXCEEDED));
        assertThat(VmInvariants.countsDirty(vm)).isTrue();
        VmInvariants.check(vm);

        var copies = new int[1];
        RuntimeHooks.install(point -> {
            if (point.equals(RuntimeHooks.COPY)) {
                copies[0]++;
            }
        });
        try {
            assertThat(change.applyAsInt(5)).isEqualTo(5);
        } finally {
            RuntimeHooks.remove();
        }
        assertThat(VmInvariants.countsDirty(vm)).isFalse();
        assertThat(copies[0]).isZero();
        VmInvariants.check(vm);
    }

    /// The host function `host.overflow`, which throws the error of a too deep recursion.
    private static int overflow() {
        throw new StackOverflowError("injected");
    }

    @Test
    void anErrorInAnOverwriteLeavesCountsNeverTooLow() {
        checkEveryInjection(fixture -> {
            var column = fixture.ownList().referenceColumn(0);
            var old = (ColumnStorage) column[0];
            column[0] = ColumnStorage.retain(fixture.element());
            ColumnStorage.release(old);
        });
    }

    @Test
    void anErrorInAReleaseOfNestedDataLeavesCountsNeverTooLow() {
        checkEveryInjection(fixture -> {
            var old = (ColumnStorage) fixture.own().get();
            fixture.own().set(null);
            ColumnStorage.release(old);
        });
    }

    @Test
    void anErrorInAClearLeavesCountsNeverTooLow() {
        checkEveryInjection(fixture -> fixture.ownList().clear());
    }

    @Test
    void anErrorInProtectionsAndTheirUnwindingLeavesCountsNeverTooLow() {
        checkEveryInjection(fixture -> {
            var pinStack = fixture.pinStack();
            var depth = pinStack.depth();
            pinStack.protect(fixture.ownList());
            pinStack.protect(fixture.element());
            var old = (ColumnStorage) fixture.own().get();
            fixture.own().set(null);
            ColumnStorage.release(old);
            pinStack.unwindTo(depth);
        });
    }

    /// An ordinary trap leaves the counts clean, since the cleanup handlers of the script frames it crossed released
    /// their counted references; any other throwable, and the `call depth exceeded` trap made from a
    /// [StackOverflowError], which no handler catches, marks them dirty, and the next outermost entry recounts them
    /// (design 8.6).
    @Test
    void ordinaryTrapLeavesTheCountsClean() throws ReflectiveOperationException {
        var storage = ColumnStorage.create(INTEGERS, 0);
        var roots = List.of(new VmCounts.Root("game.list", storage));
        var entryState = new HostEntryState(new ReturnRegisters(), new PinStack(), () -> roots);
        var entry = entry(entryState, "throwEach");

        for (var throwable = 0; throwable < THROWABLES; throwable++) {
            var kind = throwable;
            var ordinaryTrap = kind == 0;
            storage.resetCounts(3);
            assertThatThrownBy(() -> entry.accept(kind)).isNotNull();
            assertThat(entryState.countsDirty()).isEqualTo(!ordinaryTrap);
            assertThat(storage.holders()).isEqualTo(3);

            entry.accept(-1);

            assertThat(entryState.countsDirty()).isFalse();
            assertThat(storage.holders()).isEqualTo(ordinaryTrap ? 3 : 1);
        }
    }

    /// A `call depth exceeded` trap in a nested entry marks the counts dirty, but only the next outermost entry
    /// recounts them: a nested one runs while the frames outside it still hold counts of their own.
    @Test
    void onlyTheOutermostEntryRecounts() throws ReflectiveOperationException {
        var storage = ColumnStorage.create(INTEGERS, 0);
        storage.resetCounts(4);
        var entryState = new HostEntryState(
                new ReturnRegisters(), new PinStack(), () -> List.of(new VmCounts.Root("game.list", storage)));
        var inner = entry(entryState, "throwEach");
        var outer = entry(entryState, "callNested");
        nestedEntry = inner;

        outer.accept(3);

        assertThat(entriesRun).isEqualTo(2);
        assertThat(entryState.countsDirty()).isTrue();
        assertThat(storage.holders()).isEqualTo(4);
        inner.accept(-1);
        assertThat(storage.holders()).isOne();
    }

    // The targets below are package-private, not private, because only their method handles use them.

    /// Throws a `ScriptTrap`, an exception, an `Error`, or a stack overflow, by `kind`; returns for -1.
    void throwEach(int kind) {
        entriesRun++;
        if (kind < 0) {
            return;
        }
        switch (kind) {
            case 0 -> throw ApiAccess.factory().newScriptTrap(TrapKind.INVALID_ARGUMENT);
            case 1 -> throw new IllegalStateException("a host function failed");
            case 2 -> throw new InjectedError();
            default -> throw new StackOverflowError();
        }
    }

    /// Calls the nested entry with a trap, then again normally, without recounting in between.
    void callNested(int kind) {
        try {
            nestedEntry.accept(kind);
        } catch (ScriptTrap expected) {
            nestedEntry.accept(-1);
        }
    }

    private IntConsumer entry(HostEntryState entryState, String methodName) throws ReflectiveOperationException {
        var target = MethodHandles.lookup()
                .findVirtual(CountErrorTest.class, methodName, MethodType.methodType(void.class, int.class))
                .bindTo(this);
        return MethodHandleProxies.asInterfaceInstance(IntConsumer.class, HostEntry.wrap(target, entryState));
    }

    /// Runs `sequence` once on a fresh fixture to count the hook points it reaches, then once per point on a fresh
    /// fixture with an [InjectedError] thrown at it; checks each outcome.
    private static void checkEveryInjection(Consumer<Fixture> sequence) {
        var points = new ArrayList<String>();
        var fixture = Fixture.create();
        RuntimeHooks.install(points::add);
        try {
            sequence.accept(fixture);
        } finally {
            RuntimeHooks.remove();
        }
        fixture.checkExact();
        assertThat(points).isNotEmpty();
        for (var injected = 0; injected < points.size(); injected++) {
            checkInjection(sequence, injected, points.get(injected));
        }
    }

    private static void checkInjection(Consumer<Fixture> sequence, int injected, String point) {
        var fixture = Fixture.create();
        var reached = new int[1];
        RuntimeHooks.install(_ -> {
            if (reached[0] == injected) {
                throw new InjectedError();
            }
            reached[0]++;
        });
        try {
            assertThatThrownBy(() -> sequence.accept(fixture))
                    .as("the error injected at point %d (%s)", injected, point)
                    .isInstanceOf(InjectedError.class);
        } finally {
            RuntimeHooks.remove();
        }
        // As the host entry does.
        fixture.pinStack().unwindTo(0);
        VmInvariants.checkState(fixture.state(true));
        fixture.checkConsistent();
        VmCounts.recount(fixture.roots());
        fixture.checkExact();
    }

    /// An `Error` that a test hook throws, as a stack overflow or an out-of-memory error would be thrown there.
    private static final class InjectedError extends Error {

        private static final long serialVersionUID = 1;

        InjectedError() {
            super("injected", null, false, false);
        }
    }

    /// The VM state of a sequence: a module variable `list` holding a list of two lists, which `copy` shares; a
    /// variable `own` holding a list of one list nested twice, which nothing shares; and a list `element` held by
    /// `spare` only.
    private record Fixture(
            ReferenceCell list, ReferenceCell copy, ReferenceCell own, ReferenceCell spare, PinStack pinStack) {

        static Fixture create() {
            var list = ColumnStorageTest.listOfLists(2);
            var nested = ColumnStorageTest.listOfLists(1);
            var own = ColumnStorage.create(LISTS, 1);
            own.referenceColumn(0)[0] = nested;
            var fixture = new Fixture(
                    cellOf(list), cellOf(ColumnStorage.retain(list)), cellOf(own), cellOf(null), new PinStack());
            fixture.spare().set(ColumnStorage.create(INTEGERS, 0));
            return fixture;
        }

        private static ReferenceCell cellOf(@Nullable Object value) {
            var cell = new ReferenceCell();
            cell.set(value);
            return cell;
        }

        ColumnStorage ownList() {
            return (ColumnStorage) Objects.requireNonNull(own.get());
        }

        ColumnStorage element() {
            return (ColumnStorage) Objects.requireNonNull(spare.get());
        }

        List<VmCounts.Root> roots() {
            return List.of(
                    new VmCounts.Root("game.list", list.get()),
                    new VmCounts.Root("game.copy", copy.get()),
                    new VmCounts.Root("game.own", own.get()),
                    new VmCounts.Root("game.spare", spare.get()));
        }

        VmInvariants.State state(boolean countsDirty) {
            return new VmInvariants.State(roots(), pinStack, countsDirty, List.of());
        }

        void checkExact() {
            VmInvariants.checkState(state(false));
            checkConsistent();
        }

        /// Checks that each reachable storage's length is within its capacity, and its column as long as its
        /// capacity (each storage here has one column).
        void checkConsistent() {
            for (var counted : VmCounts.count(roots())) {
                var storage = counted.storage();
                assertThat(storage.length()).as(counted.path()).isBetween(0, storage.capacity());
                var columnLength = storage.shape().referenceColumns() > 0
                        ? storage.referenceColumn(0).length
                        : storage.intColumn(0).length;
                assertThat(columnLength).as(counted.path()).isEqualTo(storage.capacity());
            }
        }
    }
}
