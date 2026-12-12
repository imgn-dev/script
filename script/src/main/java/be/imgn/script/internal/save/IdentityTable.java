package be.imgn.script.internal.save;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;

/// The identity table of a reload's round trip (milestone 7 plan refinement 9, design 11.4): the Java objects and
/// subscriptions the writer passes by identity, numbered as it first meets them, so that the decoder gives the
/// rebuilt state the very same objects. Bytes that refer to it never leave the VM: a decoder given no table
/// rejects them. Used on the VM's thread, for one round trip.
public final class IdentityTable {

    private final List<Object> objects = new ArrayList<>();

    /// Each object's index: only answers whether an object was met before, never iterated.
    private final IdentityHashMap<Object, Integer> indices = new IdentityHashMap<>();

    /// Returns the index of `object`, numbering it if it is new.
    int indexOf(Object object) {
        var known = indices.get(object);
        if (known != null) {
            return known;
        }
        var index = objects.size();
        objects.add(Objects.requireNonNull(object, "object"));
        indices.put(object, index);
        return index;
    }

    /// Returns the number of objects in the table.
    int size() {
        return objects.size();
    }

    /// Returns the object of index `index`.
    Object get(int index) {
        return objects.get(index);
    }
}
