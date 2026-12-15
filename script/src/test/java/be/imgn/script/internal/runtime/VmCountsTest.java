package be.imgn.script.internal.runtime;

import static be.imgn.script.internal.runtime.ColumnStorageTest.INTEGERS;
import static be.imgn.script.internal.runtime.ColumnStorageTest.LISTS;
import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.internal.runtime.support.CaptureLayout;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.FunctionSlot;
import java.util.List;
import org.junit.jupiter.api.Test;

/// The count of counted references from a VM's roots, and the recount (milestone 5 design 2.3).
class VmCountsTest {

    private static final int CHAIN_DEPTH = 200_000;

    @Test
    void aStorageHeldByTwoRootsAndAnElementHasThreeReferences() {
        var shared = ColumnStorage.create(INTEGERS, 0);
        var list = ColumnStorage.create(LISTS, 1);
        list.referenceColumn(0)[0] = shared;
        var roots = List.of(
                new VmCounts.Root("game.first", shared),
                new VmCounts.Root("game.list", list),
                new VmCounts.Root("game.second", shared),
                new VmCounts.Root("game.name", "not a storage"),
                new VmCounts.Root("game.nothing", null));

        var counted = VmCounts.count(roots);

        assertThat(counted).extracting(VmCounts.CountedObject::object).containsExactly(shared, list);
        assertThat(counted).extracting(VmCounts.CountedObject::references).containsExactly(3, 1);
        assertThat(counted).extracting(VmCounts.CountedObject::path).containsExactly("game.first", "game.list");
    }

    @Test
    void aStorageFoundThroughElementsIsNamedByItsIndices() {
        var inner = ColumnStorage.create(INTEGERS, 0);
        var middle = ColumnStorage.create(LISTS, 3);
        middle.referenceColumn(0)[2] = inner;
        var outer = ColumnStorage.create(LISTS, 2);
        outer.referenceColumn(0)[1] = middle;

        var counted = VmCounts.count(List.of(new VmCounts.Root("game.grid", outer)));

        assertThat(counted)
                .extracting(VmCounts.CountedObject::path)
                .containsExactly("game.grid", "game.grid[1]", "game.grid[1][2]");
    }

    @Test
    void aDeepChainIsCountedWithoutRecursion() {
        var innermost = ColumnStorage.create(INTEGERS, 0);
        var outer = innermost;
        for (var level = 0; level < CHAIN_DEPTH; level++) {
            var holder = ColumnStorage.create(LISTS, 1);
            holder.referenceColumn(0)[0] = outer;
            outer = holder;
        }

        var counted = VmCounts.count(List.of(new VmCounts.Root("game.chain", outer)));

        assertThat(counted).hasSize(CHAIN_DEPTH + 1);
        assertThat(counted.getLast().object()).isSameAs(innermost);
        assertThat(counted.getLast().references()).isOne();
    }

    /// Only the first `length` entries are references: an element written but unpublished is not one.
    @Test
    void entriesBeyondTheLengthAreNotReferences() {
        var unpublished = ColumnStorage.create(INTEGERS, 0);
        var list = ColumnStorage.create(LISTS, 0);
        list.reserveSlot();
        list.referenceColumn(0)[0] = unpublished;

        var counted = VmCounts.count(List.of(new VmCounts.Root("game.list", list)));

        assertThat(counted).extracting(VmCounts.CountedObject::object).containsExactly(list);
    }

    @Test
    void theCountWritesNothing() {
        var element = ColumnStorage.create(INTEGERS, 0);
        element.resetCounts(5);
        var list = ColumnStorage.create(LISTS, 0);
        list.reserveSlot();
        list.referenceColumn(0)[0] = element;
        list.resetCounts(7);

        var _ = VmCounts.count(List.of(new VmCounts.Root("game.list", list)));

        assertThat(list.holders()).isEqualTo(7);
        assertThat(element.holders()).isEqualTo(5);
        assertThat(list.referenceColumn(0)[0]).isSameAs(element);
    }

    @Test
    void theRecountSetsTheCountsFoundAndNeutralisesUnpublishedEntries() {
        var element = ColumnStorage.create(INTEGERS, 0);
        element.resetCounts(5);
        var unpublished = ColumnStorage.create(INTEGERS, 0);
        var list = ColumnStorage.create(LISTS, 1);
        list.referenceColumn(0)[0] = element;
        list.reserveSlot();
        list.referenceColumn(0)[1] = unpublished;
        list.resetCounts(9);

        VmCounts.recount(List.of(new VmCounts.Root("game.list", list), new VmCounts.Root("game.copy", list)));

        assertThat(list.holders()).isEqualTo(2);
        assertThat(element.holders()).isOne();
        assertThat(list.referenceColumn(0)[1]).isNull();
        assertThat(unpublished.holders()).isOne();
    }

    @Test
    void theRecountLeavesImmortalStoragesAsTheyAreButCountsThroughThem() {
        var empty = ColumnStorage.createEmpty(INTEGERS);
        var element = ColumnStorage.create(INTEGERS, 0);
        element.resetCounts(3);
        var saturated = ColumnStorage.create(LISTS, 1);
        saturated.referenceColumn(0)[0] = element;
        saturated.resetCounts(Integer.MAX_VALUE - 1);
        ColumnStorage.retain(saturated);

        VmCounts.recount(List.of(new VmCounts.Root("game.empty", empty), new VmCounts.Root("game.big", saturated)));

        assertThat(empty.holders()).isEqualTo(Integer.MAX_VALUE);
        assertThat(saturated.isImmortal()).isTrue();
        assertThat(saturated.holders()).isEqualTo(Integer.MAX_VALUE);
        assertThat(element.holders()).isOne();
    }
    /// The count descends into the counted captures of function values (milestone 6 design 3), naming each by
    /// its capture, and the recount resets a mortal value's holders and leaves an immortal one as it is.
    @Test
    void aFunctionValuesCapturesAreCountedAndNamedByTheirNames() {
        var list = ColumnStorage.create(INTEGERS, 0);
        var inner = FunctionValueTest.countingValue(list, null);
        var value = FunctionValueTest.countingValue(null, inner);
        var holder = ColumnStorage.create(ColumnStorageTest.FUNCTIONS, 1);
        holder.referenceColumn(0)[0] = value;
        value.resetHolders(4);
        list.resetCounts(6);
        var constant = new FunctionSlot(FunctionValueTest.LAMBDA, CaptureLayout.none(), FunctionValueTest.target())
                .immortalValue();

        var counted = VmCounts.count(
                List.of(new VmCounts.Root("game.handlers", holder), new VmCounts.Root("game.constant", constant)));
        VmCounts.recount(
                List.of(new VmCounts.Root("game.handlers", holder), new VmCounts.Root("game.constant", constant)));

        assertThat(counted)
                .extracting(VmCounts.CountedObject::path)
                .containsExactly(
                        "game.handlers",
                        "game.constant",
                        "game.handlers[0]",
                        "game.handlers[0].inner",
                        "game.handlers[0].inner.list");
        assertThat(List.of(value.holders(), inner.holders(), list.holders())).containsExactly(1, 1, 1);
        assertThat(constant.holders()).isEqualTo(Integer.MAX_VALUE);
    }

    /// The VM's size the walk finds (milestone 8 design VS1): each root's width, a storage held twice once (a header
    /// of 64 + 24 bytes per column, and its rows), a string once per reference to it, an empty storage, an
    /// installation's constant, nothing.
    @Test
    void theSizeCountsAStorageOnceAndAStringPerReference() {
        var shared = ColumnStorage.create(INTEGERS, 2);
        var list = ColumnStorage.create(LISTS, 1);
        list.referenceColumn(0)[0] = shared;
        var roots = List.of(
                new VmCounts.Root("game.first", shared, 0, 8),
                new VmCounts.Root("game.list", list, 0, 8),
                new VmCounts.Root("game.second", shared, 0, 8),
                new VmCounts.Root("game.name", "ab", 0, 8),
                new VmCounts.Root("game.alias", "ab", 0, 8),
                new VmCounts.Root("game.empty", ColumnStorage.createEmpty(INTEGERS), 0, 8));

        assertThat(VmCounts.size(roots)).isEqualTo(6 * 8 + (64 + 24 + 2 * 4) + (64 + 24 + 8) + 2 * (48 + 2 * 2));
    }
}
