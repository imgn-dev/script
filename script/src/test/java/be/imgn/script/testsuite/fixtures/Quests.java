package be.imgn.script.testsuite.fixtures;

import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Throws the exceptions that test files map to results (milestone 3 design 6.2) with `// setup: class Quests map
/// ...`: the declared [GameException] through its undeclared subclasses [NotFoundException] and [RuleException],
/// [BadInputException] with a message and [QuietException] without one, and the unmapped [IllegalStateException].
public final class Quests {

    private final int level;
    private final List<String> launched = new ArrayList<>();

    /// Creates the quests of `level`.
    ///
    /// @throws RuleException if `level` is not positive
    public Quests(int level) {
        if (level <= 0) {
            throw new RuleException("a level is positive: " + level);
        }
        this.level = level;
    }

    /// Returns the level.
    public int level() {
        return level;
    }

    /// Returns the number `text` holds.
    ///
    /// @throws QuietException if `text` is empty
    /// @throws BadInputException if it is not a number
    public static int parse(String text) {
        if (text.isEmpty()) {
            throw new QuietException();
        }
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException _) {
            throw new BadInputException("not a number: " + text);
        }
    }

    /// Returns where the quest `name` is: only `dragon` exists.
    ///
    /// @throws RuleException for `king`
    /// @throws NotFoundException for any other name
    public String find(String name) {
        if ("dragon".equals(name)) {
            return "the dragon's lair";
        }
        if ("king".equals(name)) {
            throw new RuleException("the king is not a quest");
        }
        throw new NotFoundException("no quest named " + name);
    }

    /// Returns the quest named `name`, `quest NAME`, or `null` for `nobody`.
    ///
    /// @throws RuleException for `king`
    /// @throws NotFoundException if `name` is empty
    public @Nullable String lookup(String name) {
        if (name.isEmpty()) {
            throw new NotFoundException("a quest has a name");
        }
        if ("king".equals(name)) {
            throw new RuleException("the king is not a quest");
        }
        if ("nobody".equals(name)) {
            return null;
        }
        return "quest " + name;
    }

    /// Returns a hero named `name`.
    ///
    /// @throws NotFoundException if `name` is empty
    public Hero hero(String name) {
        if (name.isEmpty()) {
            throw new NotFoundException("a hero has a name");
        }
        return new Hero(name);
    }

    /// Launches the quest at `step`, which [#launched()] then lists.
    ///
    /// @throws RuleException if `step` is negative
    /// @throws QuietException if it is 0
    /// @throws IllegalStateException if it is above 100
    public void launch(int step) {
        if (step < 0) {
            throw new RuleException("cannot launch at " + step);
        }
        if (step == 0) {
            throw new QuietException();
        }
        if (step > 100) {
            throw new IllegalStateException("too far: " + step);
        }
        launched.add(String.valueOf(step));
    }

    /// Returns the steps launched, in order, separated by `, `; empty if none.
    public String launched() {
        return String.join(", ", launched);
    }

    /// Returns the riddle named `name`.
    ///
    /// @throws GarbledException if `name` is empty, an exception whose message cannot be read
    public String riddle(String name) {
        if (name.isEmpty()) {
            throw new GarbledException();
        }
        return "riddle " + name;
    }

    /// Returns the quest at `index`.
    ///
    /// @throws BadInputException if `index` is negative
    public String pick(int index) {
        if (index < 0) {
            throw new BadInputException("no quest at " + index);
        }
        return "quest " + index;
    }

    /// Returns the quest named `name`.
    ///
    /// @throws BadInputException if `name` is empty
    public String pick(String name) {
        if (name.isEmpty()) {
            throw new BadInputException("no quest without a name");
        }
        return "quest " + name;
    }
}
