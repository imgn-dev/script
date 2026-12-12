package be.imgn.script.testsuite;

import be.imgn.script.HostColumn;
import be.imgn.script.Vm;
import java.lang.reflect.Array;
import java.lang.reflect.InvocationTargetException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/// The arrays the test host binds to the host arrays of a file's VM (milestone 5 design 6), one per column, which
/// the fixture functions `hostArrays.setLength`, `hostArrays.rebind` and `hostArrays.setX` of [TestFixtures] change
/// while scripts run, as a game's host does between and during calls.
final class BoundHostArrays {

    private final Vm vm;
    private final Map<String, Object[]> arraysByPath = new LinkedHashMap<>();

    BoundHostArrays(Vm vm) {
        this.vm = vm;
    }

    /// Binds the host array of `step` to new arrays holding its elements, its length their number.
    void bind(SetupStep.DefineHostArray step) {
        var hostArray = vm.hostArray(step.path());
        var columns = hostArray.columns();
        var elements = step.elements();
        var arrays = new Object[columns.size()];
        for (var index = 0; index < arrays.length; index++) {
            var column = columns.get(index);
            var array = Array.newInstance(column.arrayClass().componentType(), elements.size());
            for (var element = 0; element < elements.size(); element++) {
                Array.set(array, element, valueOf(elements.get(element), column));
            }
            arrays[index] = array;
        }
        hostArray.bind(elements.size(), arrays);
        arraysByPath.put(step.path(), arrays);
    }

    /// Binds the host arrays of `target`, a VM of the same engine, to the arrays this VM's host arrays are
    /// bound to, with their lengths, and returns them: a restored VM gets the host's own arrays (milestone 7
    /// design 16.6).
    BoundHostArrays sameArraysOn(Vm target) {
        return sameArraysOn(target, List.of());
    }

    /// Binds the host arrays of `target`, a VM of an engine that declares those of this VM but `undeclared`, to
    /// the arrays this VM's are bound to, as [#sameArraysOn(Vm)] does, and returns them.
    BoundHostArrays sameArraysOn(Vm target, List<String> undeclared) {
        var same = new BoundHostArrays(target);
        for (var entry : arraysByPath.entrySet()) {
            if (undeclared.contains(entry.getKey())) {
                continue;
            }
            target.hostArray(entry.getKey()).bind(vm.hostArray(entry.getKey()).length(), entry.getValue());
            same.arraysByPath.put(entry.getKey(), entry.getValue());
        }
        return same;
    }

    /// `hostArrays.setLength(i32)`: sets the length of each host array the file binds.
    void setLength(int length) {
        for (var path : arraysByPath.keySet()) {
            vm.hostArray(path).setLength(length);
        }
    }

    /// `hostArrays.rebind()`: binds each host array the file binds to copies of its arrays, keeping its length.
    void rebind() {
        for (var entry : arraysByPath.entrySet()) {
            var arrays = entry.getValue();
            var copies = new Object[arrays.length];
            for (var index = 0; index < arrays.length; index++) {
                var length = Array.getLength(arrays[index]);
                copies[index] = Array.newInstance(arrays[index].getClass().componentType(), length);
                System.arraycopy(arrays[index], 0, copies[index], 0, length);
            }
            var hostArray = vm.hostArray(entry.getKey());
            hostArray.bind(hostArray.length(), copies);
            entry.setValue(copies);
        }
    }

    /// `hostArrays.setX(i32, f32)`: writes `value` at `index` of the first `f32` column of each host array the file
    /// binds that has one, as the host writes its own arrays.
    void setX(int index, float value) {
        for (var arrays : arraysByPath.values()) {
            for (var array : arrays) {
                if (array instanceof float[] floats) {
                    floats[index] = value;
                    break;
                }
            }
        }
    }

    /// Returns the value of `column` in `element`: the element itself for a scalar, or the component its path names
    /// in a record.
    private static Object valueOf(Object element, HostColumn column) {
        if (!(element instanceof Record)) {
            return element;
        }
        var value = element;
        for (var name : column.name().split("\\.", -1)) {
            value = component((Record) value, name);
        }
        return value;
    }

    private static Object component(Record record, String name) {
        for (var component : record.getClass().getRecordComponents()) {
            if (component.getName().equals(name)) {
                try {
                    return component.getAccessor().invoke(record);
                } catch (IllegalAccessException | InvocationTargetException failure) {
                    throw new IllegalStateException("cannot read the component " + name + " of " + record, failure);
                }
            }
        }
        throw new IllegalStateException("no component " + name + " in " + record);
    }
}
