package be.imgn.script.testsuite;

import java.io.IOException;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.function.Supplier;

/// The Java objects of one run of a test file that its saves hold, each known by an id: the position at which a
/// save first met it (milestone 7 design 16.6, S14). The VMs of one run share the table, so that a VM restored
/// from a save holds the very objects the saved VM held, as a game binds its own objects again, and saving it
/// again writes the same ids.
///
/// The fixture codecs ([FixtureCodec]) find the table of the run through [#CURRENT], which the test host binds
/// around each save and restore: an engine's codecs are shared by every file, and files run concurrently.
final class FixtureObjects {

    /// The table of the save or restore running on this thread.
    static final ScopedValue<FixtureObjects> CURRENT = ScopedValue.newInstance();

    private final List<Object> objects = new ArrayList<>();

    /// Each object's id: only answers whether an object has one, never iterated.
    private final IdentityHashMap<Object, Integer> ids = new IdentityHashMap<>();

    /// Runs `action` with this table as the table of the codecs, and returns its result.
    <T> T during(Supplier<T> action) {
        return ScopedValue.where(CURRENT, this).call(action::get);
    }

    /// Returns the id of `object`, giving it the next one if it has none.
    int idOf(Object object) {
        var id = ids.get(object);
        if (id != null) {
            return id;
        }
        ids.put(object, objects.size());
        objects.add(object);
        return objects.size() - 1;
    }

    /// Returns the object of `id`.
    ///
    /// @throws IOException if no object has that id
    Object objectOf(int id) throws IOException {
        if (id < 0 || id >= objects.size()) {
            throw new IOException("no fixture object has the id " + id);
        }
        return objects.get(id);
    }

    /// Returns the table of the save or restore running on this thread.
    ///
    /// @throws IOException if none runs: a save or restore outside the test host
    static FixtureObjects current() throws IOException {
        if (!CURRENT.isBound()) {
            throw new IOException("the fixture codecs run only in the saves and restores of the test host");
        }
        return CURRENT.get();
    }
}
