package be.imgn.script.internal.runtime;

import static be.imgn.script.internal.runtime.ColumnStorageTest.INTEGERS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.ScriptTrap;
import be.imgn.script.TrapKind;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.PinStack;
import be.imgn.script.internal.runtime.support.ReturnRegisters;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.List;
import org.junit.jupiter.api.Test;

/// The VM's pin stack (milestone 5 design 3.2), and its unwinding by the host entries (design 8.6).
class PinStackTest {

    private final PinStack pinStack = new PinStack();
    private final HostEntryState entryState = new HostEntryState(new ReturnRegisters(), pinStack, List::of);
    private final ColumnStorage outerStorage = ColumnStorage.create(INTEGERS, 0);
    private final ColumnStorage innerStorage = ColumnStorage.create(INTEGERS, 0);
    private int depthAfterInnerTrap = -1;
    private int nestingInside = -1;

    @Test
    void aCountingProtectionPushesAnEntryAndAddsAHolder() {
        var storage = ColumnStorage.create(INTEGERS, 0);
        var depth = pinStack.depth();

        pinStack.protect(storage);

        assertThat(depth).isZero();
        assertThat(pinStack.depth()).isOne();
        assertThat(pinStack.storageAt(0)).isSameAs(storage);
        assertThat(pinStack.kindAt(0)).isEqualTo(PinStack.COUNTING);
        assertThat(storage.holders()).isEqualTo(2);
        assertThat(storage.pins()).isZero();
        assertThat(storage.lends()).isZero();
    }

    @Test
    void protectingNullPushesNothing() {
        pinStack.protect(null);

        assertThat(pinStack.depth()).isZero();
    }

    @Test
    void unwindingPopsTheEntriesAboveTheDepthAndReleasesThem() {
        var first = ColumnStorage.create(INTEGERS, 0);
        var second = ColumnStorage.create(INTEGERS, 0);
        pinStack.protect(first);
        var depth = pinStack.depth();
        pinStack.protect(second);
        pinStack.protect(second);

        pinStack.unwindTo(depth);

        assertThat(pinStack.depth()).isOne();
        assertThat(pinStack.storageAt(1)).isNull();
        assertThat(second.holders()).isOne();
        assertThat(first.holders()).isEqualTo(2);
    }

    /// Every exit of an operation may unwind: an exit that finds the stack at or below its depth does nothing.
    @Test
    void exitsByDepthAreIdempotent() {
        var storage = ColumnStorage.create(INTEGERS, 0);
        pinStack.protect(storage);

        pinStack.unwindTo(0);
        pinStack.unwindTo(0);
        pinStack.unwindTo(1);

        assertThat(pinStack.depth()).isZero();
        assertThat(storage.holders()).isOne();
    }

    /// A protection outliving every other holder is the last: undoing it releases the storage and its contents.
    @Test
    void aProtectionThatWasTheLastHolderReleasesTheContents() {
        var list = ColumnStorageTest.listOfLists(1);
        var element = (ColumnStorage) list.referenceColumn(0)[0];
        pinStack.protect(list);
        ColumnStorage.release(list);
        assertThat(list.holders()).isOne();

        pinStack.unwindTo(0);

        assertThat(list.holders()).isZero();
        assertThat(element.holders()).isZero();
    }

    @Test
    void theStackGrowsAsDeepAsItIsProtected() {
        var storage = ColumnStorage.create(INTEGERS, 0);
        var protections = 100;

        for (var index = 0; index < protections; index++) {
            pinStack.protect(storage);
        }

        assertThat(pinStack.depth()).isEqualTo(protections);
        assertThat(storage.holders()).isEqualTo(protections + 1);
        pinStack.unwindTo(0);
        assertThat(storage.holders()).isOne();
    }

    /// The protections of a trapping call are undone by its host entry, which leaves the counts clean: the cleanup
    /// handlers of the script frames an ordinary trap crosses release their counted references (design 8.6).
    @Test
    void hostEntryUnwindsWithoutMarkingDirty() throws ReflectiveOperationException {
        var entry = runnableEntry("protectInnerAndTrap");

        assertThatThrownBy(entry::run).isInstanceOf(ScriptTrap.class);

        assertThat(pinStack.depth()).isZero();
        assertThat(innerStorage.holders()).isOne();
        assertThat(entryState.countsDirty()).isFalse();
        assertThat(entryState.nesting()).isZero();
    }

    /// A host function that catches the trap of an inner call into the VM leaves the outer call's protections intact:
    /// the inner entry undoes only its own.
    @Test
    void nestedHostEntriesUndoOnlyTheirOwnEntries() throws ReflectiveOperationException {
        var entry = runnableEntry("protectOuterAndCallInner");

        entry.run();

        assertThat(depthAfterInnerTrap).isOne();
        assertThat(pinStack.depth()).isZero();
        assertThat(outerStorage.holders()).isOne();
        assertThat(innerStorage.holders()).isOne();
        assertThat(entryState.nesting()).isZero();
    }

    @Test
    void anEntryThatReturnsCountsItselfInAndOut() throws ReflectiveOperationException {
        var entry = runnableEntry("checkNesting");

        entry.run();

        assertThat(nestingInside).isOne();
        assertThat(entryState.nesting()).isZero();
        assertThat(entryState.countsDirty()).isFalse();
    }

    // The targets below are package-private, not private, because only their method handles use them.

    void protectInnerAndTrap() {
        pinStack.protect(innerStorage);
        throw ApiAccess.factory().newScriptTrap(TrapKind.INVALID_ARGUMENT);
    }

    /// Protects the outer storage, calls an entry that protects the inner one and traps, catches the trap as a host
    /// function may, records the depth, and unwinds its own protection as an operation's end does.
    void protectOuterAndCallInner() throws ReflectiveOperationException {
        var depth = pinStack.depth();
        pinStack.protect(outerStorage);
        var inner = runnableEntry("protectInnerAndTrap");
        try {
            inner.run();
        } catch (ScriptTrap expected) {
            depthAfterInnerTrap = pinStack.depth();
        }
        pinStack.unwindTo(depth);
    }

    void checkNesting() {
        nestingInside = entryState.nesting();
    }

    private Runnable runnableEntry(String methodName) throws ReflectiveOperationException {
        var target = MethodHandles.lookup()
                .findVirtual(PinStackTest.class, methodName, MethodType.methodType(void.class))
                .bindTo(this);
        return MethodHandleProxies.asInterfaceInstance(Runnable.class, HostEntry.wrap(target, entryState));
    }
}
