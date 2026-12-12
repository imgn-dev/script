package be.imgn.script.examples.saves;

import be.imgn.script.Engine;
import be.imgn.script.Migration;
import be.imgn.script.Mismatch;
import be.imgn.script.Resolution;
import be.imgn.script.SavedVm;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

/// A minimal game host that saves its scripts' state between turns and restores it, as a game saves and loads.
///
/// The engine declares the class [Monster], with a **codec** that saves a monster by its id
/// (`Engine.Builder.declareCodec`), and the event `monsterSlain(Monster)`. Each VM defines the host function
/// `dice.roll`, which draws from the VM's random generator. Two modules hold the game's state:
///
/// - `party` keeps the heroes in a list of structs, the inventory in a map and the slain monsters, Java objects, in
///   a list; its `fight` raises `monsterSlain`;
/// - `quests` keeps its hunts as **subscriptions** to `monsterSlain` whose handlers capture what they hunt, and
///   notes every kill in a **declared handler**.
///
/// The example plays the same game four ways:
///
/// 1. without interruption, six turns;
/// 2. three turns, then **`vm.save()`**, then **`vm.restore`** of the save into a new VM, which plays the three
///    other turns: both games end in the same state, and save to the same bytes;
/// 3. the save of the sixth turn restored into a new VM with a **patched module**: a field added to a struct, which
///    takes its default, and a variable renamed, which a **`Migration`** resolves;
/// 4. a **hot reload** of the quests with a new declared handler: `vm.reload` keeps the state and the
///    subscriptions, and the next kill runs the new handler.
///
/// A host declares again on a new VM what is not script state, here the host function, before it restores a save
/// into it. The save keeps the generator's state, so the dice of the restored game roll as they would have.
public final class SavesExample {

    /// The turn after which the second game is saved.
    static final int SAVED_TURN = 3;

    /// The number of turns of the first two games.
    static final int TURNS = 6;

    /// The resource of the module `party`.
    static final String PARTY = "party.script";

    /// The resource of the patched module `party`.
    static final String PATCHED_PARTY = "party-patched.script";

    /// The migration of the patched module: the variable `inventory` of `party` is now called `backpack`.
    static final Migration RENAME_INVENTORY = mismatch -> {
        if (mismatch instanceof Mismatch.VariableMissing missing
                && missing.module().equals("party")
                && missing.variable().equals("inventory")) {
            return Resolution.rename("backpack");
        }
        return Resolution.fail();
    };

    /// The seed of every game's random generator.
    private static final long SEED = 11;

    /// The host's bestiary, which the codec finds monsters in by id.
    private static final List<Monster> BESTIARY = List.of(
            new Monster(0, "goblin scout", "goblin", 6, 3),
            new Monster(1, "goblin archer", "goblin", 8, 4),
            new Monster(2, "grey wolf", "wolf", 10, 5),
            new Monster(3, "cave troll", "troll", 14, 8));

    /// The monster of each turn, by id: turn 1 is the first.
    private static final List<Integer> ENCOUNTERS = List.of(0, 2, 1, 3, 0, 2, 1, 3);

    private static final String QUESTS = "quests.script";
    private static final String RELOADED_QUESTS = "quests-reloaded.script";

    private final PrintStream out;
    private final Engine engine = Engine.builder()
            .declareClass(Monster.class)
            .declareCodec("monster", Monster.class, new MonsterCodec(BESTIARY))
            .declareEvent("monsterSlain", ScriptType.of(Monster.class))
            .build();

    SavesExample(PrintStream out) {
        this.out = out;
    }

    /// Runs the example, printing the story to the standard output.
    ///
    /// @param args ignored
    public static void main(String[] args) {
        run(System.out);
    }

    /// Runs the example, printing the story to `out`. The story is the same on every run.
    ///
    /// @param out where the host and the scripts print
    public static void run(PrintStream out) {
        new SavesExample(out).play();
    }

    private void play() {
        out.println("== A game of " + TURNS + " turns, without interruption ==");
        var uninterrupted = newGame();
        playTurns(uninterrupted, 1, TURNS);
        report(uninterrupted);

        out.println("== The same game, saved after turn " + SAVED_TURN + " and restored into a new VM ==");
        var first = newGame();
        playTurns(first, 1, SAVED_TURN);
        var save = first.save();
        out.println("Saved after turn " + SAVED_TURN + ": " + save.length + " bytes.");
        var restored = newVm();
        restore(restored, save, PARTY, Migration.DEFAULT);
        playTurns(restored, SAVED_TURN + 1, TURNS);
        report(restored);
        var expected = uninterrupted.save();
        out.println("Both games save to the same " + expected.length + " bytes: "
                + Arrays.equals(restored.save(), expected) + ".");

        out.println("== The save of turn " + TURNS + ", restored with a patched module ==");
        var patched = newVm();
        var resolved = restore(patched, expected, PATCHED_PARTY, RENAME_INVENTORY);
        for (var mismatch : resolved) {
            out.println("Migration: " + mismatch.description() + ": renamed to backpack.");
        }
        playTurns(patched, TURNS + 1, TURNS + 1);
        report(patched);

        out.println("== A hot reload of the quests ==");
        var reported = reloadQuests(patched);
        out.println("Reloaded the quests, keeping their state and their subscriptions.");
        for (var mismatch : reported) {
            out.println("Reload: " + mismatch.description());
        }
        playTurns(patched, TURNS + 2, TURNS + 2);
        report(patched);
    }

    /// Returns a new VM in which a new game is loaded.
    Vm newGame() {
        var vm = newVm();
        vm.loadAll(sources(PARTY, QUESTS));
        return vm;
    }

    /// Returns a new VM, seeded, with the host function `dice.roll` defined, but no module: a VM to load a new game
    /// into, or to restore a save into.
    Vm newVm() {
        var vm = engine.newVm(out::println);
        vm.random().seed(SEED);
        vm.defineFunction("dice.roll", Roll.class, sides -> vm.random().rangeI32(1, sides));
        return vm;
    }

    /// Restores `save` into `vm`, a VM of [#newVm()], with the module `party` of the resource `party` and the
    /// quests, asking `migration` about every mismatch.
    List<Mismatch> restore(Vm vm, byte[] save, String party, Migration migration) {
        var modules = engine.compileAll(sources(party, QUESTS), vm.definitions());
        return vm.restore(SavedVm.parse(save), modules, migration);
    }

    /// Reloads the module `quests` of the game in `vm` with its new version, whose declared handler pays a bounty.
    List<Mismatch> reloadQuests(Vm vm) {
        return vm.reload(List.of(module("quests", RELOADED_QUESTS)));
    }

    /// Plays the turns `first` to `last` of the game in `vm`.
    void playTurns(Vm vm, int first, int last) {
        var fight = vm.function("party", "fight", Encounter.class);
        for (var turn = first; turn <= last; turn++) {
            var monster = BESTIARY.get(ENCOUNTERS.get(turn - 1));
            out.println("[turn " + turn + "] A " + monster.name() + " attacks.");
            fight.fight(monster);
        }
    }

    /// Prints the state of the game in `vm`.
    void report(Vm vm) {
        vm.function("party", "report", Runnable.class).run();
        vm.function("quests", "report", Runnable.class).run();
    }

    private static List<Source> sources(String party, String quests) {
        return List.of(module("party", party), module("quests", quests));
    }

    /// Returns the module `moduleName`, whose text is the resource `file` of the folder `saves`.
    private static Source module(String moduleName, String file) {
        var name = "saves/" + file;
        try (var input = SavesExample.class.getClassLoader().getResourceAsStream(name)) {
            if (input == null) {
                throw new IllegalStateException("the resource " + name + " is missing");
            }
            return Source.of(moduleName + ".script", new String(input.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }
}
