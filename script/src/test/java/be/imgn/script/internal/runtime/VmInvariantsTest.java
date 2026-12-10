package be.imgn.script.internal.runtime;

import static be.imgn.script.internal.runtime.ColumnStorageTest.INTEGERS;
import static be.imgn.script.internal.runtime.ColumnStorageTest.LISTS;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.PinStack;
import java.util.List;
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

        assertThatThrownBy(() ->
                        VmInvariants.checkState(new VmInvariants.State(List.of(), pinStack, false, List.of(empty))))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("an empty storage of shape I//i32 is no longer the empty storage: length 1");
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

    private VmInvariants.State state(List<VmCounts.Root> roots, boolean countsDirty) {
        return new VmInvariants.State(roots, pinStack, countsDirty, List.of());
    }

    private static VmCounts.Root root(String name, ColumnStorage storage) {
        return new VmCounts.Root(name, storage);
    }
}
