package be.imgn.script.examples.guards;

import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/// A minimal game host whose guards are steered by a script, `guards/guards.script`, that works directly on the
/// host's own Java objects.
///
/// The host **declares its classes** on the engine, which makes them script types:
///
/// - [Guard], every public member but [Guard#teleport(int)], which the declaration **hides**;
/// - [World], narrowed to the members it **exposes**: scripts may look at the wall and catch the thief, while the
///   members that add guards, move the thief, make noises and end a tick stay the host's;
/// - [Route], whose parser's [RouteFormatException] is **mapped**: a script gets it as an `Err` value;
/// - [Noise], the nullable result of [World#noiseNear(int, int)], and the enum [Alert].
///
/// It defines the wall as the read-only global variable `world`, of the declared type `World`, loads the script and
/// calls its exported functions as Java interfaces: `readOrders` once, then `tick` once per tick, while the host moves
/// the thief along its plan.
public final class GuardsExample {

    /// Where the thief climbs onto the wall: between Anna's patrol and Bert's.
    private static final int ROPE = 12;

    /// The thief's moves, one per tick. It waits at the rope until Anna walks away, follows her to the treasury's
    /// window at 8, and breaks a pot there while taking the gold. Then it sneaks east behind Bert, towards the
    /// stairs at the east end.
    private static final List<ThiefMove> THIEF_PLAN = List.of(
            ThiefMove.to(ROPE),
            ThiefMove.to(ROPE),
            ThiefMove.to(ROPE),
            ThiefMove.to(ROPE),
            ThiefMove.to(11),
            ThiefMove.to(10),
            ThiefMove.to(9),
            ThiefMove.to(8),
            ThiefMove.noisily(8, "a pot breaking"),
            ThiefMove.to(9),
            ThiefMove.to(10),
            ThiefMove.to(11),
            ThiefMove.to(ROPE),
            ThiefMove.to(13),
            ThiefMove.to(14),
            ThiefMove.to(15),
            ThiefMove.to(16),
            ThiefMove.to(17),
            ThiefMove.to(18),
            ThiefMove.to(19),
            ThiefMove.to(20),
            ThiefMove.to(21));

    /// The guards of the night, as the level describes them. Cole's orders are not a route: the script tells him to
    /// hold his post.
    private static final List<Posting> POSTINGS = List.of(
            new Posting("Anna", 8, "8-2"), new Posting("Bert", 20, "20-16"), new Posting("Cole", 0, "the west tower"));

    private final PrintStream out;
    private final World world = new World(ROPE);
    private final Vm vm;

    private GuardsExample(PrintStream out) {
        this.out = out;
        for (var posting : POSTINGS) {
            world.addGuard(new Guard(posting.name(), posting.position(), posting.orders()));
        }
        // Scripts print to the same stream as the host, so the story reads in order.
        vm = newEngine().newVm(out::println);
        vm.defineReadOnlyVariable("world", ScriptType.of(World.class), world);
    }

    /// Runs the example, printing the story to the standard output.
    ///
    /// @param args ignored
    public static void main(String[] args) {
        run(System.out);
    }

    /// Runs the example, printing the story to `out`. The story is the same on every run.
    ///
    /// @param out where the host and the script print
    public static void run(PrintStream out) {
        new GuardsExample(out).play();
    }

    /// The engine, with the example's classes declared as scripts see them.
    static Engine newEngine() {
        return Engine.builder()
                .declareClass(Alert.class)
                .declareClass(Noise.class)
                .declareClass(Route.class, route -> route.mapException("parse", RouteFormatException.class))
                .declareClass(Guard.class, guard -> guard.hide("teleport"))
                .declareClass(
                        World.class,
                        wall -> wall.expose(
                                "distance", "guardCount", "guard", "thiefPosition", "noiseNear", "catchThief"))
                .build();
    }

    private void play() {
        vm.load(resource("guards/guards.script"));
        var readOrders = vm.function("guards", "readOrders", Runnable.class);
        var tick = vm.function("guards", "tick", Runnable.class);

        readOrders.run();
        for (var index = 0; index < THIEF_PLAN.size(); index++) {
            var move = THIEF_PLAN.get(index);
            world.moveThief(move.position());
            out.println(tickHeadline(index + 1, move));
            var noise = move.noise();
            if (noise != null) {
                world.makeNoise(new Noise(move.position(), noise));
            }
            tick.run();
            world.endTick();
            out.println(guardPositions());
            var captor = world.captor();
            if (captor != null) {
                out.println("The thief spends the night in the cells, thanks to " + captor.name() + ".");
                return;
            }
        }
        out.println("The thief slips down the east stairs with the gold.");
    }

    private static String tickHeadline(int tickNumber, ThiefMove move) {
        var headline = "[tick " + tickNumber + "] The thief is at " + move.position() + ".";
        var noise = move.noise();
        return noise == null ? headline : headline + " Noise: " + noise + ".";
    }

    /// Where each guard stands and how alert it is, as `Anna 4 calm, Bert 13 suspicious`.
    private String guardPositions() {
        var positions = new ArrayList<String>();
        for (var index = 0; index < world.guardCount(); index++) {
            var guard = world.guard(index);
            var alert = guard.alert().name().toLowerCase(Locale.ROOT);
            positions.add(guard.name() + " " + guard.position() + " " + alert);
        }
        return "  " + String.join(", ", positions);
    }

    /// Returns the script `name` of the resources, its module named after the file alone: the example's folder
    /// (`mods/` in `mods/game.script`) only keeps the examples apart, so the module is `game`, not `mods.game`.
    private static Source resource(String name) {
        try (var input = GuardsExample.class.getClassLoader().getResourceAsStream(name)) {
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

    /// A guard at the start of the night.
    ///
    /// @param name the guard's name
    /// @param position where the guard stands
    /// @param orders the guard's written orders
    private record Posting(String name, int position, String orders) {}

    /// Where the thief goes during a tick, and the noise it makes there, if any.
    ///
    /// @param position where the thief is during the tick
    /// @param noise what guards can hear, or `null` if the thief makes no noise
    private record ThiefMove(int position, @Nullable String noise) {

        static ThiefMove to(int position) {
            return new ThiefMove(position, null);
        }

        static ThiefMove noisily(int position, String noise) {
            return new ThiefMove(position, noise);
        }
    }
}
