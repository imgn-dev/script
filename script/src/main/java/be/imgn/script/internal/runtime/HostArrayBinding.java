package be.imgn.script.internal.runtime;

import be.imgn.script.HostColumn;
import be.imgn.script.internal.runtime.support.ColumnShape;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.Meter;
import be.imgn.script.internal.save.evolution.DetachedState;
import be.imgn.script.internal.vm.Signature.HostArraySignature;
import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// One host array of a VM (milestone 5 design 6): the storage the VM holds for it, with its permanent pin, and the
/// arrays the host bound to it, which [#bind(int, Object[])] and [#setLength(int)] check before they change anything
/// (design 6.2). The public `HostArray` delegates to it.
public final class HostArrayBinding {

    private final HostArraySignature signature;
    private final List<HostColumn> columns;
    private final ColumnStorage storage;
    private final HostArrayBindings vmBindings;

    /// The arrays bound, in column order; empty arrays until the host binds its own.
    private Object[] arrays;

    HostArrayBinding(HostArraySignature signature, HostArrayBindings vmBindings, @Nullable Meter meter) {
        var layout = HostArrays.layoutOf(signature);
        this.signature = signature;
        this.columns = layout.columns();
        this.storage = ColumnStorage.createHostArray(new ColumnShape(layout.descriptor(), meter));
        this.vmBindings = vmBindings;
        this.arrays = emptyArrays(columns);
    }

    private static Object[] emptyArrays(List<HostColumn> columns) {
        var empty = new Object[columns.size()];
        for (var index = 0; index < empty.length; index++) {
            empty[index] = Array.newInstance(columns.get(index).arrayClass().componentType(), 0);
        }
        return empty;
    }

    /// Returns the host array's path.
    public String name() {
        return signature.name();
    }

    /// Returns the host array's signature.
    public HostArraySignature signature() {
        return signature;
    }

    /// Returns the columns, in column order.
    public List<HostColumn> columns() {
        return columns;
    }

    /// Returns the length scripts see.
    public int length() {
        return storage.length();
    }

    /// Returns the storage the VM holds for the host array: what a unit's linkage entry of the host array resolves
    /// to (design 8.4), and a root of the VM's counts.
    public ColumnStorage storage() {
        return storage;
    }

    /// Returns the length of the shortest array bound, the most elements a restore may write (milestone 7
    /// design K8); [Integer#MAX_VALUE] for an element type without columns.
    int boundCapacity() {
        var capacity = Integer.MAX_VALUE;
        for (var array : arrays) {
            capacity = Math.min(capacity, Array.getLength(array));
        }
        return capacity;
    }

    /// Returns whether `array` is one of the arrays bound to this host array: the same array, since an array's
    /// `equals` is its identity.
    boolean holds(Object array) {
        for (var bound : arrays) {
            if (bound.equals(array)) {
                return true;
            }
        }
        return false;
    }

    /// Binds `newArrays`, a copy of the host's argument that no one else holds, and sets the length, after the
    /// checks of design 6.2.
    ///
    /// @throws IllegalArgumentException naming the column if an argument is wrong
    /// @throws IllegalStateException if a loop pins the host array or a loan holds it
    public void bind(int newLength, Object[] newArrays) {
        if (newArrays.length != columns.size()) {
            throw new IllegalArgumentException("host array '" + name() + "' has " + columns.size() + " columns "
                    + columnNames() + ", but " + newArrays.length + " arrays were given");
        }
        for (var index = 0; index < newArrays.length; index++) {
            checkArray(index, newArrays);
        }
        checkLength(newLength, newArrays);
        requireNotHeld();
        storage.bindHost(newLength, newArrays);
        arrays = newArrays;
    }

    /// Sets the length, keeping the bound arrays, after the checks of design 6.2.
    ///
    /// @throws IllegalArgumentException if the length is negative or larger than an array's
    /// @throws IllegalStateException if a loop pins the host array or a loan holds it
    public void setLength(int newLength) {
        checkLength(newLength, arrays);
        requireNotHeld();
        storage.setHostLength(newLength);
    }

    /// Returns a copy of the first [#length()] elements of each bound array, by column, which
    /// [#restoreContents(int, List)] writes back: what a transaction records of a host array the engine opts into
    /// saves (milestone 8 design TX3).
    List<DetachedState.HostColumnValues> contents() {
        var length = length();
        var contents = new ArrayList<DetachedState.HostColumnValues>();
        for (var index = 0; index < arrays.length; index++) {
            var copy = Array.newInstance(arrays[index].getClass().componentType(), length);
            System.arraycopy(arrays[index], 0, copy, 0, length);
            contents.add(new DetachedState.HostColumnValues(columns.get(index).name(), copy));
        }
        return contents;
    }

    /// Writes the saved contents of the host array into the arrays the host bound, `newLength` elements of each of
    /// `columns`, and sets the length (milestone 7 design K8, 10.1 phase 2): a column the save lacks keeps the
    /// host's contents. A restore matched the columns and checked the length against the arrays.
    ///
    /// @throws IllegalArgumentException if the length is larger than an array's
    void restoreContents(int newLength, List<DetachedState.HostColumnValues> columns) {
        checkLength(newLength, arrays);
        for (var column : columns) {
            var index = columnIndex(column.name());
            System.arraycopy(column.values(), 0, arrays[index], 0, newLength);
        }
        storage.setHostLength(newLength);
    }

    private int columnIndex(String name) {
        for (var index = 0; index < columns.size(); index++) {
            if (columns.get(index).name().equals(name)) {
                return index;
            }
        }
        throw new IllegalStateException("host array '" + name() + "' has no column '" + name + "'");
    }

    /// Checks the array of column `index` among `newArrays`: present, of exactly the column's class, given once, and
    /// bound to no other host array of the VM.
    private void checkArray(int index, Object[] newArrays) {
        var column = columns.get(index);
        var array = newArrays[index];
        if (array == null) {
            throw columnProblem(column, "its array is null");
        }
        if (array.getClass() != column.arrayClass()) {
            throw columnProblem(
                    column,
                    "its array must be a " + column.arrayClass().getSimpleName() + ", not a "
                            + array.getClass().getSimpleName());
        }
        for (var earlier = 0; earlier < index; earlier++) {
            if (array.equals(newArrays[earlier])) {
                throw columnProblem(
                        column,
                        "its array is also given for column '"
                                + columns.get(earlier).name() + "'");
            }
        }
        var other = vmBindings.otherHolderOf(array, this);
        if (other != null) {
            throw columnProblem(column, "its array is bound to the host array '" + other.name() + "'");
        }
    }

    /// Checks that `newLength` is at least 0 and at most the length of each of `newArrays`.
    private void checkLength(int newLength, Object[] newArrays) {
        if (newLength < 0) {
            throw new IllegalArgumentException(
                    "the length of host array '" + name() + "' cannot be negative: " + newLength);
        }
        for (var index = 0; index < newArrays.length; index++) {
            var available = Array.getLength(newArrays[index]);
            if (newLength > available) {
                throw columnProblem(
                        columns.get(index),
                        "its array has " + available + " entries, fewer than the length " + newLength);
            }
        }
    }

    /// Checks that no script loop pins the host array beyond its permanent pin and no loan holds it (design 6.2).
    private void requireNotHeld() {
        if (storage.pins() > 1) {
            throw new IllegalStateException(
                    "host array '" + name() + "' cannot be bound or resized while a script loop iterates it");
        }
        if (storage.lends() > 0) {
            throw new IllegalStateException(
                    "host array '" + name() + "' cannot be bound or resized while a script has borrowed it");
        }
    }

    private IllegalArgumentException columnProblem(HostColumn column, String problem) {
        return new IllegalArgumentException(
                "column '" + column.name() + "' of host array '" + name() + "': " + problem);
    }

    private String columnNames() {
        return columns.stream().map(HostColumn::name).toList().toString();
    }
}
