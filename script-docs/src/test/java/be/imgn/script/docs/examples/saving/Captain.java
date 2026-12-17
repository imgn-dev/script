package be.imgn.script.docs.examples.saving;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/// A captain of the game's roster: a Java object that script state holds, saved by [CaptainCodec].
public final class Captain {

    private static final Map<String, Captain> ROSTER = new ConcurrentHashMap<>();

    private final String name;

    private Captain(String name) {
        this.name = name;
    }

    /// Returns the captain named `name`, the same object at each call.
    public static Captain named(String name) {
        return ROSTER.computeIfAbsent(name, Captain::new);
    }

    /// Returns the captain's name.
    public String name() {
        return name;
    }
}
