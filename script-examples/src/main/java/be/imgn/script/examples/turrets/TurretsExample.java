package be.imgn.script.examples.turrets;

import static java.util.Objects.requireNonNull;

import be.imgn.script.Engine;
import be.imgn.script.GlobalVariable;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/// A minimal game host whose turrets are steered by a script, `turrets/turrets.script`, that keeps their state in
/// value types: structs, a sum type, vectors and quaternions, none of which allocates.
///
/// The host **maps its own records** to the script's built-in types, so values cross the Java boundary as the host's
/// classes: [Vector3] for `vec3` and [Orientation] for `quat`. It **declares a record as a struct**, [Tally], and
/// defines the global variable `score` of that type, which the script updates field by field and the host reads as a
/// record. It **declares its classes** [World], [Drone], [Scout] and [Tank], so the script can match drones by type.
///
/// It defines the battlefield as the read-only global variable `world`, loads the script and calls its exported
/// functions through Java interfaces: `configure` for each line of the turrets' configuration, then `tick` once per
/// tick while drones fly, and last `aimPoint`, which takes and returns a [Vector3].
public final class TurretsExample {

    /// The seconds between two ticks.
    private static final float TICK_SECONDS = 0.5f;

    /// The last tick, should drones still fly by then.
    private static final int LAST_TICK = 30;

    /// The turrets' configuration, as a level file would give it. The last line is not a number: the script keeps the
    /// setting's default.
    private static final List<String> CONFIGURATION = List.of("damage = 3", "range = 14", "cooldown = soon");

    /// The mounts of the turrets, on either side of the base.
    private static final Map<String, Vector3> MOUNTS =
            Map.of("east", new Vector3(4, 0, 0), "west", new Vector3(-4, 0, 0));

    /// The attacking wave: drones fly south, one step of their velocity per tick, towards the base at the origin.
    private static final List<Launch> WAVE = List.of(
            new Launch(Scout::new, "Wasp", new Vector3(6, 2, 20), new Vector3(0, 0, -2)),
            new Launch(Tank::new, "Rhino", new Vector3(-2, 0, 18), new Vector3(0, 0, -1)),
            new Launch(Scout::new, "Hornet", new Vector3(-10, 2, 26), new Vector3(0.5f, 0, -2)));

    private final PrintStream out;
    private final World world = new World(wave(), MOUNTS);
    private final Vm vm;
    private final GlobalVariable score;

    private TurretsExample(PrintStream out) {
        this.out = out;
        // Scripts print to the same stream as the host, so the story reads in order.
        vm = newEngine().newVm(out::println);
        vm.defineReadOnlyVariable("world", ScriptType.of(World.class), world);
        // A global variable of a struct type: the script reads and writes its fields, the host its whole record.
        score = vm.defineVariable("score", ScriptType.of(Tally.class), new Tally(0, 0, 0));
    }

    /// Runs the example, printing the story to the standard output.
    ///
    /// @param args ignored
    public static void main(String[] args) {
        run(System.out);
    }

    /// Runs the example, printing the story to `out`. The story is the same on every run and every machine.
    ///
    /// @param out where the host and the script print
    public static void run(PrintStream out) {
        new TurretsExample(out).play();
    }

    /// The engine, with the example's records and classes declared as scripts see them.
    static Engine newEngine() {
        return Engine.builder()
                .mapRecord(Vector3.class, "vec3")
                .mapRecord(Orientation.class, "quat")
                .declareStruct(Tally.class)
                .declareClass(Drone.class)
                .declareClass(Scout.class)
                .declareClass(Tank.class)
                .declareClass(World.class)
                .build();
    }

    /// The drones of the attacking wave, made afresh for each run.
    private static List<Drone> wave() {
        var drones = new ArrayList<Drone>();
        for (var launch : WAVE) {
            drones.add(launch.type().create(launch.name(), launch.position(), launch.velocity()));
        }
        return drones;
    }

    private void play() {
        vm.load(resource("turrets/turrets.script"));
        var configuration = vm.function("turrets", "configure", Configuration.class);
        var tick = vm.function("turrets", "tick", Tick.class);
        var sight = vm.function("turrets", "aimPoint", Sight.class);

        for (var line : CONFIGURATION) {
            configuration.read(line);
        }
        for (var tickNumber = 1; tickNumber <= LAST_TICK && dronesFlying(); tickNumber++) {
            var crashed = world.moveDrones();
            var now = tickNumber * TICK_SECONDS;
            out.println("[" + now + " s] " + dronePositions());
            for (var drone : crashed) {
                out.println(drone.name() + " crashes into the base!");
            }
            tick.tick(now);
            out.println("  " + turretHeadings());
        }
        for (var turret : world.headings().keySet()) {
            // The bridge of 'aimPoint' takes the record apart into the script's 'vec3' and builds the result's record.
            out.println("The " + turret + " turret aims at " + sight.aimPoint(world.mount(turret)) + ".");
        }
        // `get` returns an `Object`, `null` only for a nullable type: for a struct, a new instance of its record.
        var tally = (Tally) requireNonNull(score.get());
        out.println("Score: " + tally.shots() + " shots, " + tally.damage() + " damage, " + tally.downed()
                + " drones down.");
    }

    private boolean dronesFlying() {
        for (var drone : world.drones()) {
            if (!drone.isDown()) {
                return true;
            }
        }
        return false;
    }

    /// Where each drone that still flies is, as `Wasp (6.0, 2.0, 18.0) 2 hp, Rhino ...`.
    private String dronePositions() {
        var positions = new ArrayList<String>();
        for (var drone : world.drones()) {
            if (!drone.isDown()) {
                positions.add(drone.name() + " " + drone.position() + " " + drone.hitPoints() + " hp");
            }
        }
        return positions.isEmpty() ? "No drone flies." : String.join(", ", positions);
    }

    /// Where each turret faces, as `east 12°, west -30°`.
    private String turretHeadings() {
        var headings = new ArrayList<String>();
        for (var entry : world.headings().entrySet()) {
            headings.add(entry.getKey() + " " + entry.getValue().headingDegrees() + "°");
        }
        return String.join(", ", headings);
    }

    /// Returns the script `name` of the resources, its module named after the file alone: the example's folder
    /// (`mods/` in `mods/game.script`) only keeps the examples apart, so the module is `game`, not `mods.game`.
    private static Source resource(String name) {
        try (var input = TurretsExample.class.getClassLoader().getResourceAsStream(name)) {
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

    /// The script's exported function `configure`, called through `vm.function`.
    public interface Configuration {

        /// Reads one line of the turrets' configuration.
        ///
        /// @param line a setting, such as `damage = 3`
        void read(String line);
    }

    /// The script's exported function `tick`, called through `vm.function`.
    public interface Tick {

        /// Lets every turret think once.
        ///
        /// @param now the game's time, in seconds
        void tick(float now);
    }

    /// The script's exported function `aimPoint`, which takes and returns a `vec3`: through `vm.function`, a struct
    /// crosses as its primary record, here [Vector3].
    public interface Sight {

        /// Where the turret nearest to `mount` aims.
        ///
        /// @param mount a point near the turret's mount
        /// @return the point straight ahead of the turret, at the end of its range
        Vector3 aimPoint(Vector3 mount);
    }

    /// Makes a drone of one type.
    private interface DroneType {

        Drone create(String name, Vector3 position, Vector3 velocity);
    }

    /// A drone of the wave, as the level describes it.
    ///
    /// @param type the drone's type
    /// @param name the drone's name
    /// @param position where the drone takes off
    /// @param velocity how far the drone flies each tick
    private record Launch(DroneType type, String name, Vector3 position, Vector3 velocity) {}
}
