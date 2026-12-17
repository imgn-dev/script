package be.imgn.script.examples.events;

import be.imgn.script.CompiledModule;
import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.IntBinaryOperator;

/// A minimal game host whose fight is followed by script modules that react to its events.
///
/// The engine **declares the events** `entityHit(Monster, i32)` and `entityDied(Monster)`, the class [Monster]
/// they carry, the clock [Timer] and the interface [Alarm] a script function converts to. The VM defines the
/// host's clock as the read-only global variable `timer`.
///
/// Three modules are **loaded together** with `vm.loadAll`, listed in an order that does not matter, since the
/// VM installs each module after the modules it imports, and otherwise in the order of their names:
///
/// - `combat` exports the damage rules and the struct `Drop`, which the host and the two other modules share;
/// - `achievements` imports `combat` and handles both events with **declared handlers**, and **subscribes** a
///   lambda that cancels its own subscription once it has seen what it waited for;
/// - `loot` imports `combat`, adds a `combat.Drop` for each monster that dies, **passes callbacks** to the host's
///   timer, removes the expired drops with `removeWhere` and lists the others with `sortBy`.
///
/// The host deals each blow with `combat.damage`, called through an [IntBinaryOperator], then **raises the
/// events** through [EntityHit] and [EntityDied], implementations that `vm.event` returns, and advances the clock.
public final class EventsExample {

    /// The blows of the fight, one per turn: who is hit, and the roll of the blow.
    private static final List<Blow> BLOWS = List.of(
            new Blow(0, 9),
            new Blow(1, 5),
            new Blow(0, 18),
            new Blow(1, 12),
            new Blow(2, 7),
            new Blow(2, 19),
            new Blow(3, 2),
            new Blow(2, 20),
            new Blow(3, 6));

    private final PrintStream out;
    private final Timer timer = new Timer();
    private final List<Monster> monsters = List.of(
            new Monster("goblin", 1, 8),
            new Monster("wolf", 2, 12),
            new Monster("troll", 4, 40),
            new Monster("rat", 0, 4));
    private final Vm vm;

    private EventsExample(PrintStream out) {
        this.out = out;
        // Scripts print to the same stream as the host, so the story reads in order.
        vm = newEngine().newVm(out::println);
        vm.defineReadOnlyVariable("timer", ScriptType.of(Timer.class), timer);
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
        new EventsExample(out).play();
    }

    /// The engine, with the example's classes and events declared.
    static Engine newEngine() {
        return Engine.builder()
                .declareClass(Alarm.class)
                .declareClass(Monster.class)
                .declareClass(Timer.class)
                .declareEvent("entityHit", ScriptType.of(Monster.class), ScriptType.I32)
                .declareEvent("entityDied", ScriptType.of(Monster.class))
                .build();
    }

    private void play() {
        var modules = vm.loadAll(List.of(
                resource("events/loot.script"),
                resource("events/achievements.script"),
                resource("events/combat.script")));
        out.println("Loaded "
                + String.join(
                        ", ", modules.stream().map(CompiledModule::moduleName).toList()) + ".");
        var damage = vm.function("combat", "damage", IntBinaryOperator.class);
        var entityHit = vm.event("entityHit", EntityHit.class);
        var entityDied = vm.event("entityDied", EntityDied.class);

        for (var index = 0; index < BLOWS.size(); index++) {
            var blow = BLOWS.get(index);
            var monster = monsters.get(blow.target());
            out.println(
                    "[turn " + (index + 1) + "] A blow rolls " + blow.roll() + " against the " + monster.name() + ".");
            if (monster.isDead()) {
                out.println("  The " + monster.name() + " is already dead.");
            } else {
                var dealt = damage.applyAsInt(blow.roll(), monster.armor());
                monster.takeDamage(dealt);
                out.println("  The " + monster.name() + " takes " + dealt + " damage, " + Math.max(monster.health(), 0)
                        + " health left.");
                entityHit.raise(monster, dealt);
                if (monster.isDead()) {
                    entityDied.raise(monster);
                }
            }
            timer.tick();
        }
        vm.function("loot", "report", Runnable.class).run();
        vm.function("achievements", "report", Runnable.class).run();
    }

    /// Returns the script `name` of the resources, its module named after the file alone: the example's folder
    /// (`mods/` in `mods/game.script`) only keeps the examples apart, so the module is `game`, not `mods.game`.
    private static Source resource(String name) {
        try (var input = EventsExample.class.getClassLoader().getResourceAsStream(name)) {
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

    /// A blow of the fight.
    ///
    /// @param target the index of the monster it hits
    /// @param roll the roll of the blow, from 1 to 20
    private record Blow(int target, int roll) {}
}
