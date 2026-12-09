package be.imgn.script.testsuite.fixtures;

import be.imgn.script.testsuite.ScriptField;
import org.jspecify.annotations.Nullable;

/// Fields that scripts assign (milestone 3 design 4.1): a static one, and instance fields of a declared supertype,
/// of a non-null and a nullable text, and a `final` one, which scripts can only read.
public final class Settings {

    /// The volume: a static field, which scripts assign through the class. Each test file sets it before reading it,
    /// since every file shares the class.
    @ScriptField
    public static int volume = 5;

    /// The favourite entity: a field of a declared supertype, which accepts a value of any of its subclasses.
    @ScriptField
    public Entity favourite = new Entity("rock");

    /// The title: a non-null text.
    @ScriptField
    public String title = "untitled";

    /// The motto: a nullable text, `null` at first.
    @ScriptField
    public @Nullable String motto;

    /// The version: a `final` field.
    @ScriptField
    public final int version;

    /// Creates settings of version 1, entitled `untitled`, without a motto, whose favourite is an entity named `rock`.
    public Settings() {
        this.version = 1;
    }

    /// Returns what Java sees of the settings: `title (motto), favourite: Class name`, with `no motto` when there is
    /// none.
    public String summary() {
        var shownMotto = motto == null ? "no motto" : motto;
        return title + " (" + shownMotto + "), favourite: "
                + favourite.getClass().getSimpleName() + " " + favourite.name();
    }
}
