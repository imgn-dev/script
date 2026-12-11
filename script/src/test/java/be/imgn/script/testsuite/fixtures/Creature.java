package be.imgn.script.testsuite.fixtures;

import be.imgn.script.CallbackFixtures;
import be.imgn.script.testsuite.ScriptField;
import org.jspecify.annotations.Nullable;

/// A creature with hit points and a callback a script assigns to one of its fields, which it runs when it dies
/// (milestone 6 design 5.1).
public final class Creature {

    /// The creature's hit points.
    @ScriptField
    public int hp = 10;

    /// What runs when the creature dies, if anything.
    @ScriptField
    public CallbackFixtures.@Nullable Callback onDeath;

    private final String name;

    /// Creates a creature named `name`.
    public Creature(String name) {
        this.name = name;
    }

    /// Returns the creature's name.
    public String name() {
        return name;
    }

    /// Sets the hit points to 0, then runs [#onDeath], if set.
    public void die() {
        hp = 0;
        var callback = onDeath;
        if (callback != null) {
            callback.run();
        }
    }
}
