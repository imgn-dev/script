package be.imgn.script.examples.dialogue;

import be.imgn.script.Engine;
import be.imgn.script.GlobalVariable;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

/// A minimal game host whose dialogue lines carry conditions written in script, such as the persuasion check
/// `roll("1d20") + character.current.MOD >= 12`.
///
/// The host sets up a VM the way a game would:
///
/// - **global definitions** that every script and snippet sees: the current character as read-only variables
///   (`character.current.name`, `character.current.MOD`), the party's gold and the quest's stage as variables
///   scripts may assign, and the host function `roll`, which draws from the VM's random generator;
/// - a **quest module**, `dialogue/quest.script`, whose module variables keep the quest's progress and whose exported
///   functions the host calls as Java interfaces;
/// - a **dialogue tree** whose conditions are snippets, compiled once into `BooleanSupplier` handles and evaluated
///   each time a line is reached.
///
/// The party then talks to the village elder, hunts wolves and claims the bounty. Every roll comes from the VM's
/// generator, so a seed replays the same story on every machine.
public final class DialogueExample {

    /// The seed when the command line gives none.
    private static final long DEFAULT_SEED = 42;

    /// The raise of the bounty that a successful persuasion check earns.
    private static final int PERSUADED_BONUS_PERCENT = 50;

    /// The condition of a line that can always be said.
    private static final String ALWAYS = "true";

    private static final PartyMember ARIA = new PartyMember("Aria", 3);
    private static final PartyMember BROM = new PartyMember("Brom", -1);

    private final PrintStream out;
    private final Vm vm;
    private final GlobalVariable currentName;
    private final GlobalVariable currentModifier;
    private final GlobalVariable partyGold;

    private DialogueExample(PrintStream out, long seed) {
        this.out = out;
        // Scripts print to the same stream as the host, so the story reads in order.
        this.vm = Engine.create().newVm(out::println);
        vm.random().seed(seed);

        // Scripts can read the current character but not change it: the host sets it whenever another member of
        // the party acts, through these handles, with no name lookup.
        currentName = vm.defineReadOnlyVariable("character.current.name", ScriptType.STRING, "");
        currentModifier = vm.defineReadOnlyVariable("character.current.MOD", ScriptType.I32, 0);
        partyGold = vm.defineVariable("party.gold", ScriptType.I32, 0);
        vm.defineVariable("wolfHunt.stage", ScriptType.STRING, "offered");
        vm.defineFunction("roll", Roll.class, this::roll);
    }

    /// Runs the example, printing the story to the standard output.
    ///
    /// @param args an optional seed for the VM's random generator; 42 without one
    public static void main(String[] args) {
        var seed = args.length == 0 ? DEFAULT_SEED : Long.parseLong(args[0]);
        run(System.out, seed);
    }

    /// Runs the example, printing the story to `out`. The same seed prints the same story.
    ///
    /// @param out where the host and the scripts print
    /// @param seed the seed of the VM's random generator
    public static void run(PrintStream out, long seed) {
        new DialogueExample(out, seed).play();
    }

    private void play() {
        // The module's functions are compiled against the globals defined above, so it is loaded after them.
        vm.load(resource("dialogue/quest.script"));
        var accept = vm.function("quest", "accept", Runnable.class);
        var wolfKilled = vm.function("quest", "wolfKilled", Runnable.class);
        var payBounty = vm.function("quest", "payBounty", IntConsumer.class);
        var elder = elderDialogue(accept, payBounty);

        talk(BROM, elder);
        act(BROM, wolfKilled);
        act(ARIA, wolfKilled);
        talk(ARIA, elder);
        act(ARIA, wolfKilled);
        talk(BROM, elder);
        talk(ARIA, elder);
        out.println("The party's purse holds " + partyGold.getInt() + " gold.");
    }

    /// The elder's dialogue tree. Each condition is compiled here, once: a mistake in one is a compile error when
    /// the dialogue loads, not when a player first reaches the line.
    private List<DialogueLine> elderDialogue(Runnable accept, IntConsumer payBounty) {
        return List.of(
                line(
                        "wolfHunt.stage == \"offered\"",
                        "Elder: Wolves raid our flock every night. Will you hunt them?",
                        line(ALWAYS, "> We will.", accept)),
                line("wolfHunt.stage == \"hunting\"", "Elder: I can still hear them howling in the hills."),
                line(
                        "wolfHunt.stage == \"done\"",
                        "Elder: The hills are quiet at last. Here is your bounty.",
                        line(
                                ALWAYS,
                                "> Surely a safe flock is worth more than that?",
                                line(
                                        "roll(\"1d20\") + character.current.MOD >= 12",
                                        "Elder: You drive a hard bargain. Half as much again, then.",
                                        () -> payBounty.accept(PERSUADED_BONUS_PERCENT)),
                                line(ALWAYS, "Elder: A bounty is a bounty.", () -> payBounty.accept(0)))),
                line(ALWAYS, "Elder: Millbrook will not forget what you did."));
    }

    private DialogueLine line(String condition, String text, DialogueLine... replies) {
        return line(condition, text, () -> {}, replies);
    }

    private DialogueLine line(String condition, String text, Runnable action, DialogueLine... replies) {
        var handle = vm.snippet(condition, BooleanSupplier.class);
        return new DialogueLine(handle, text, action, List.of(replies));
    }

    private void talk(PartyMember speaker, List<DialogueLine> dialogue) {
        out.println("[" + speaker.name() + " talks to the elder]");
        makeCurrent(speaker);
        say(dialogue);
    }

    private void act(PartyMember actor, Runnable action) {
        makeCurrent(actor);
        action.run();
    }

    /// Says the first of `lines` whose condition holds, then goes on with its replies.
    private void say(List<DialogueLine> lines) {
        for (var line : lines) {
            if (line.condition().getAsBoolean()) {
                out.println(line.text());
                line.action().run();
                say(line.replies());
                return;
            }
        }
    }

    private void makeCurrent(PartyMember member) {
        currentName.set(member.name());
        currentModifier.setInt(member.charismaModifier());
    }

    /// The host function `roll`. It shows each roll, so that a reader of the story sees why a check succeeded.
    private int roll(String dice) {
        var total = Dice.roll(vm.random(), dice);
        out.println("(" + currentName.get() + " rolls " + dice + ": " + total + ")");
        return total;
    }

    /// Returns the script `name` of the resources, its module named after the file alone: the example's folder
    /// (`mods/` in `mods/game.script`) only keeps the examples apart, so the module is `game`, not `mods.game`.
    private static Source resource(String name) {
        try (var input = DialogueExample.class.getClassLoader().getResourceAsStream(name)) {
            if (input == null) {
                throw new IllegalStateException("the resource " + name + " is missing");
            }
            var module = name.substring(name.lastIndexOf('/') + 1, name.length() - ".script".length());
            return Source.of(name, new String(input.readAllBytes(), StandardCharsets.UTF_8))
                    .withModuleName(module);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    /// A member of the party.
    ///
    /// @param name the name shown in the story and seen by scripts as `character.current.name`
    /// @param charismaModifier what persuasion checks add to the roll, seen as `character.current.MOD`
    private record PartyMember(String name, int charismaModifier) {}
}
