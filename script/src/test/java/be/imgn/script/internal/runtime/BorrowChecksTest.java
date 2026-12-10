package be.imgn.script.internal.runtime;

import static be.imgn.script.internal.runtime.ColumnStorageTest.INTEGERS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.internal.runtime.support.BorrowChecks;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import org.junit.jupiter.api.Test;

/// The test-only borrow checker (milestone 5 design 13, plan refinement 6).
class BorrowChecksTest {

    @Test
    void aHeldAndUnchangedStoragePassesItsChecks() {
        var storage = ColumnStorage.create(INTEGERS, 0);
        var version = BorrowChecks.read(storage);

        assertThatCode(() -> BorrowChecks.check(storage, version, 3, 5)).doesNotThrowAnyException();
        assertThatCode(() -> BorrowChecks.held(storage, 5)).doesNotThrowAnyException();
    }

    @Test
    void anImmortalStorageIsAlwaysHeld() {
        var empty = ColumnStorage.createEmpty(INTEGERS);
        var version = BorrowChecks.read(empty);
        ColumnStorage.release(empty);

        assertThatCode(() -> BorrowChecks.check(empty, version, 1, 2)).doesNotThrowAnyException();
        assertThatCode(() -> BorrowChecks.held(empty, 2)).doesNotThrowAnyException();
    }

    @Test
    void aReleasedStorageFailsTheCheckNamingBothLines() {
        var storage = ColumnStorage.create(INTEGERS, 0);
        var version = BorrowChecks.read(storage);

        ColumnStorage.release(storage);

        assertThatThrownBy(() -> BorrowChecks.check(storage, version, 3, 5))
                .isInstanceOf(AssertionError.class)
                .hasMessage("borrow check: the collection read on line 3 was released before its use on line 5");
    }

    @Test
    void aChangedStorageFailsTheCheckNamingBothLines() {
        var storage = ColumnStorage.create(INTEGERS, 0);
        var version = BorrowChecks.read(storage);

        BorrowChecks.changed(storage);

        assertThat(BorrowChecks.read(storage)).isNotEqualTo(version);
        assertThatThrownBy(() -> BorrowChecks.check(storage, version, 4, 9))
                .isInstanceOf(AssertionError.class)
                .hasMessage("borrow check: the collection read on line 4 was changed before its use on line 9");
    }

    @Test
    void heldFailsForAReleasedStorage() {
        var storage = ColumnStorage.create(INTEGERS, 0);

        ColumnStorage.release(storage);

        assertThatThrownBy(() -> BorrowChecks.held(storage, 7))
                .isInstanceOf(AssertionError.class)
                .hasMessage("borrow check: the collection used on line 7 was released before that use");
    }

    @Test
    void nullPassesEveryCheck() {
        assertThat(BorrowChecks.read(null)).isZero();
        assertThatCode(() -> {
                    BorrowChecks.check(null, 1, 1, 2);
                    BorrowChecks.held(null, 2);
                    BorrowChecks.changed(null);
                })
                .doesNotThrowAnyException();
    }
}
