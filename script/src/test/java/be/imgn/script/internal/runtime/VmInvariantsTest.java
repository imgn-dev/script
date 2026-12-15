package be.imgn.script.internal.runtime;

import static be.imgn.script.internal.runtime.ColumnStorageTest.INTEGERS;
import static be.imgn.script.internal.runtime.ColumnStorageTest.LISTS;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.Engine;
import be.imgn.script.Source;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.PinStack;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.Test;

/// The test oracle of value semantics fails on each broken invariant, naming the storage by its path.
class VmInvariantsTest {

    private final PinStack pinStack = new PinStack();

    @Test
    void exactCountsPass() {
        var list = ColumnStorageTest.listOfLists(2);
        ColumnStorage.retain(list);
        var empty = ColumnStorage.createEmpty(INTEGERS);

        assertThatCode(() -> VmInvariants.checkState(
                        state(List.of(root("game.list", list), root("game.copy", list), root("game.e", empty)), false)))
                .doesNotThrowAnyException();
    }

    @Test
    void aHolderTooManyFailsNamingThePath() {
        var list = ColumnStorageTest.listOfLists(2);
        var element = (ColumnStorage) list.referenceColumn(0)[1];
        ColumnStorage.retain(element);

        assertThatThrownBy(() -> VmInvariants.checkState(state(List.of(root("game.list", list)), false)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("game.list[1]: holders 2, expected 1");
    }

    @Test
    void dirtyCountsMayBeTooHighButNeverTooLow() {
        var list = ColumnStorageTest.listOfLists(1);
        ColumnStorage.retain(list);

        assertThatCode(() -> VmInvariants.checkState(state(List.of(root("game.list", list)), true)))
                .doesNotThrowAnyException();
        var roots = List.of(root("game.list", list), root("game.a", list), root("game.b", list));
        assertThatThrownBy(() -> VmInvariants.checkState(state(roots, true)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("game.list: holders 2, expected at least 3");
    }

    @Test
    void entriesLeftOnThePinStackFailBetweenHostCalls() {
        var list = ColumnStorage.create(INTEGERS, 0);
        pinStack.protect(list);

        assertThatThrownBy(() -> VmInvariants.checkState(state(List.of(), false)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("the pin stack holds 1 entries between host calls");
    }

    @Test
    void anEmptyStorageThatGrewFails() {
        var empty = ColumnStorage.createEmpty(INTEGERS);
        empty.reserveSlot();
        empty.appendSlot();

        assertThatThrownBy(() -> VmInvariants.checkState(
                        new VmInvariants.State(List.of(), pinStack, false, List.of(empty), List.of())))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("an empty storage of shape I//i32 is no longer the empty storage: length 1");
    }

    /// A proxy cached in an installation constant calls a frozen value (milestone 6 design 5.2): one that reaches
    /// a mortal storage fails.
    @Test
    void aProxiedValueReachingAMortalStorageFails() {
        var proxied = FunctionValueTest.countingValue(ColumnStorage.create(INTEGERS, 0), null);

        assertThatThrownBy(() -> VmInvariants.checkState(
                        new VmInvariants.State(List.of(), pinStack, false, List.of(), List.of(proxied))))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("is not immortal, though a proxy calls it");
    }

    @Test
    void aStorageThatReachesItselfFails() {
        var outer = ColumnStorage.create(LISTS, 1);
        var inner = ColumnStorage.create(LISTS, 1);
        outer.referenceColumn(0)[0] = inner;
        inner.referenceColumn(0)[0] = outer;
        outer.resetCounts(2);

        assertThatThrownBy(() -> VmInvariants.checkState(state(List.of(root("game.loop", outer)), false)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("game.loop: reaches itself");
    }

    /// From inside a call, the protections on the pin stack are holders the roots do not show.
    @Test
    void midCallTheProtectionsCountAsHolders() {
        var list = ColumnStorage.create(INTEGERS, 0);
        var local = ColumnStorage.create(INTEGERS, 0);
        pinStack.protect(list);
        pinStack.protect(local);
        ColumnStorage.release(local);

        assertThatCode(() -> VmInvariants.checkStateMidCall(state(List.of(root("game.list", list)), false)))
                .doesNotThrowAnyException();
        ColumnStorage.release(local);
        assertThatThrownBy(() -> VmInvariants.checkStateMidCall(state(List.of(root("game.list", list)), false)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("the storage of entry 1 of the pin stack: holders 0, expected at least 1");
    }

    /// A function value's holders are checked as a storage's, and the violation names it by its capture path.
    @Test
    void aFunctionValueHolderTooManyFailsNamingThePath() {
        var inner = FunctionValueTest.countingValue(null, null);
        var value = FunctionValueTest.countingValue(null, inner);
        inner.resetHolders(2);

        assertThatThrownBy(() -> VmInvariants.checkState(state(List.of(new VmCounts.Root("game.f", value)), false)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("game.f.inner: holders 2, expected 1");
    }

    /// A scoped value is borrowed from the arena: held by a root, it fails (F11 rule 8), and the arena must be
    /// empty between host calls.
    @Test
    void aScopedValueHeldByARootFails() {
        var scoped = pinStack.pushScoped(FunctionValueTest.countingSlot());

        assertThatThrownBy(() -> VmInvariants.checkState(state(List.of(new VmCounts.Root("game.f", scoped)), false)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("game.f: a scoped function value is held outside the arena")
                .hasMessageContaining("the arena holds 1 scoped values between host calls");
        assertThatCode(() -> VmInvariants.checkStateMidCall(state(List.of(), false)))
                .doesNotThrowAnyException();
        pinStack.unwindTo(0);
    }

    /// A function value that reaches itself through a captured list fails as a storage does.
    @Test
    void aFunctionValueThatReachesItselfThroughACapturedListFails() {
        var list = ColumnStorage.create(ColumnStorageTest.FUNCTIONS, 1);
        var value = FunctionValueTest.countingValue(list, null);
        list.referenceColumn(0)[0] = value;
        value.resetHolders(2);

        assertThatThrownBy(() -> VmInvariants.checkState(state(List.of(new VmCounts.Root("game.f", value)), false)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("game.f: reaches itself");
    }

    /// Each scoped entry of the pin stack must hold a scoped value: one that left that state is a broken arena.
    @Test
    void aScopedEntryWhoseValueIsNoLongerScopedFails() {
        var scoped = pinStack.pushScoped(FunctionValueTest.countingSlot());
        scoped.resetHolders(1);

        assertThatThrownBy(() -> VmInvariants.checkStateMidCall(state(List.of(), false)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("the scoped entry 0 of the pin stack holds no scoped value");
        scoped.resetHolders(Integer.MIN_VALUE);
        pinStack.unwindTo(0);
    }

    /// A metered VM's accounted size must equal the size the walk of its state finds (milestone 8 design VS5): a
    /// place that stores data without accounting it makes them differ.
    @Test
    void anAccountedSizeThatDiffersFromTheWalkFails() {
        var vm = Engine.builder().metering(true).build().newVm(_ -> {});
        vm.load(Source.of("game.script", "var names = [\"a\", \"b\"];"));
        var runtime = ApiAccess.factory().runtimeOf(vm);

        assertThatCode(() -> VmInvariants.check(vm)).doesNotThrowAnyException();
        var size = vm.size();
        Objects.requireNonNull(runtime.meter()).adjust(1);
        assertThatThrownBy(() -> VmInvariants.check(vm))
                .isInstanceOf(AssertionError.class)
                .hasMessage("the VM's size is wrong: accounted " + (size + 1)
                        + " bytes, but the walk of its state finds " + size);
    }

    private VmInvariants.State state(List<VmCounts.Root> roots, boolean countsDirty) {
        return new VmInvariants.State(roots, pinStack, countsDirty, List.of(), List.of());
    }

    private static VmCounts.Root root(String name, ColumnStorage storage) {
        return new VmCounts.Root(name, storage);
    }
}
