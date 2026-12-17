package be.imgn.script.examples.cutscene;

import be.imgn.script.Engine;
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
import java.util.Set;

/// A game host that plays a cutscene and a quest written as **coroutines**, and saves the game in the middle of the
/// scene.
///
/// The module `village` tells the scene as script code that waits: the cutscene holds each line of the elder for a
/// number of seconds (`wait 2.0;`), the quest asks the player a question and waits until the game's UI writes the
/// answer into the global variable `dialogue.choice` (`wait until ...`), then waits until the player slew three
/// wolves, and pays the party. Each part is a coroutine function that the one before waits for with
/// `wait f(args)`, which also takes the answer `choose` returns.
///
/// The host defines the global variables `dialogue.choice` and `party.gold`, starts the scene by calling the
/// exported function `begin`, then **advances** the VM by half a second per tick with `vm.advance`: each tick
/// resumes the coroutines that are ready. At fixed ticks the player picks an answer, which the host writes into
/// `dialogue.choice`, and slays a wolf, through the exported function `slayWolf`.
///
/// The example plays the scene twice: without interruption; then saved with **`vm.save()`** while the elder speaks,
/// with what **`vm.inspect()`** shows of the suspended coroutines, and restored into a new VM, which plays the ticks
/// left. The save holds the coroutines, each where it waits, with its locals, so the restored scene goes on as the
/// uninterrupted one, and both end in the same state: they save to the same bytes.
public final class CutsceneExample {

    /// The seconds of game time each tick advances.
    static final float TICK_SECONDS = 0.5f;

    /// The number of ticks of the scene.
    static final int TICKS = 17;

    /// The tick after which the second game is saved: the elder is speaking.
    static final int SAVED_TICK = 4;

    /// The tick at which the player picks the first answer.
    private static final int ANSWER_TICK = 10;

    /// The ticks at which the player slays a wolf.
    private static final Set<Integer> WOLF_TICKS = Set.of(12, 13, 15);

    /// The gold the party holds when the scene starts.
    private static final int STARTING_GOLD = 20;

    private static final String MODULE = "village";

    private final PrintStream out;
    private final Engine engine = Engine.create();

    CutsceneExample(PrintStream out) {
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
        new CutsceneExample(out).play();
    }

    private void play() {
        out.println("== The scene, played without interruption ==");
        var uninterrupted = newGame();
        playTicks(uninterrupted, 1, TICKS);
        report(uninterrupted);

        out.println("== The same scene, saved after tick " + SAVED_TICK + " and restored into a new VM ==");
        var first = newGame();
        playTicks(first, 1, SAVED_TICK);
        out.println("The coroutines at the save:");
        for (var coroutine : first.inspect().coroutines()) {
            out.println("  " + coroutine.function() + ": " + coroutine.state() + " at " + coroutine.location());
        }
        var save = first.save();
        out.println("Saved after tick " + SAVED_TICK + ": " + save.length + " bytes.");
        var restored = newVm();
        restore(restored, save);
        playTicks(restored, SAVED_TICK + 1, TICKS);
        report(restored);
        var expected = uninterrupted.save();
        out.println("Both games save to the same " + expected.length + " bytes: "
                + Arrays.equals(restored.save(), expected) + ".");
    }

    /// Returns a new VM in which the scene is loaded and begun.
    Vm newGame() {
        var vm = newVm();
        vm.load(module());
        vm.function(MODULE, "begin", Runnable.class).run();
        return vm;
    }

    /// Returns a new VM with the global variables defined, but no module: a VM to load a new game into, or to restore
    /// a save into.
    Vm newVm() {
        var vm = engine.newVm(out::println);
        vm.defineVariable("dialogue.choice", ScriptType.I32, 0);
        vm.defineVariable("party.gold", ScriptType.I32, STARTING_GOLD);
        return vm;
    }

    /// Restores `save` into `vm`, a VM of [#newVm()].
    void restore(Vm vm, byte[] save) {
        var modules = engine.compileAll(List.of(module()), vm.definitions());
        vm.restore(SavedVm.parse(save), modules);
    }

    /// Plays the ticks `first` to `last` of the scene in `vm`: what the player does at each, then the tick.
    void playTicks(Vm vm, int first, int last) {
        for (var tick = first; tick <= last; tick++) {
            if (tick == ANSWER_TICK) {
                out.println("[tick " + tick + "] The player picks answer 1.");
                vm.variable("dialogue.choice").setInt(1);
            }
            if (WOLF_TICKS.contains(tick)) {
                out.println("[tick " + tick + "] The player slays a wolf.");
                vm.function(MODULE, "slayWolf", Runnable.class).run();
            }
            vm.advance(TICK_SECONDS);
        }
    }

    /// Prints the state of the scene in `vm`.
    void report(Vm vm) {
        out.println("The party holds " + vm.variable("party.gold").getInt() + " gold; "
                + vm.inspect().coroutines().size() + " coroutines are left.");
    }

    /// Returns the module `village`, whose text is the resource `cutscene/village.script`: the folder only keeps the
    /// examples apart, so the module is named explicitly rather than after the path.
    private static Source module() {
        var name = "cutscene/" + MODULE + ".script";
        try (var input = CutsceneExample.class.getClassLoader().getResourceAsStream(name)) {
            if (input == null) {
                throw new IllegalStateException("the resource " + name + " is missing");
            }
            return Source.of(name, new String(input.readAllBytes(), StandardCharsets.UTF_8))
                    .withModuleName(MODULE);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }
}
