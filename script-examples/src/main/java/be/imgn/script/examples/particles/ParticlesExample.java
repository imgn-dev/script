package be.imgn.script.examples.particles;

import be.imgn.script.Engine;
import be.imgn.script.HostArray;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Locale;
import java.util.function.IntSupplier;

/// A minimal game host whose sparks a script moves, `particles/fireworks.script`, while the host keeps them in its
/// own arrays.
///
/// The host owns the sparks as **columns**: `float[]`s of their positions and velocities and a `boolean[]` of whether
/// each flies, as an engine written for speed keeps them. It **declares a host array** of the struct `Spark` on its
/// engine ([Engine.Builder#declareHostArray(String, ScriptType)]), after the records [Vector] and [Spark] as structs,
/// and **binds** its arrays in its VM ([HostArray#bind(int, Object...)]). Scripts then read and write the sparks in
/// place, as the global `particles`, with no copy and no object per spark: the host sees each change in its arrays at
/// once, and its own writes are what scripts read.
///
/// Each frame, the script integrates the sparks with a `for var` loop. A burst queues new sparks in a script list,
/// which the script merges into the host's columns through the host function `emitter.spawn`, called outside any loop
/// over `particles`: the host then writes the spark's scalars into a free entry and raises the length scripts see with
/// [HostArray#setLength(int)], which a running loop over the host array would refuse.
public final class ParticlesExample {

    /// The most sparks the host's arrays hold.
    private static final int CAPACITY = 10;

    /// The seconds between two frames.
    private static final float FRAME_SECONDS = 0.25f;

    /// How many frames the example runs.
    private static final int FRAMES = 12;

    /// The bursts of the show, each before the frame of its number.
    private static final Burst[] BURSTS = {
        new Burst(1, 0, 2, 5), new Burst(4, 3, 1, 4), new Burst(7, -2, 3, 6),
    };

    private final PrintStream out;
    private final Vm vm;
    private final HostArray sparks;
    private final float[] positionsX = new float[CAPACITY];
    private final float[] positionsY = new float[CAPACITY];
    private final float[] velocitiesX = new float[CAPACITY];
    private final float[] velocitiesY = new float[CAPACITY];
    private final boolean[] flying = new boolean[CAPACITY];

    /// How many entries of the arrays scripts see.
    private int length;

    private ParticlesExample(PrintStream out) {
        this.out = out;
        // Scripts print to the same stream as the host, so the story reads in order.
        vm = newEngine().newVm(out::println);
        vm.defineFunction("emitter.spawn", Emitter.class, this::spawn);
        sparks = vm.hostArray("particles");
        // One array per column, in the order of the struct's scalars; no spark flies yet.
        sparks.bind(0, positionsX, positionsY, velocitiesX, velocitiesY, flying);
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
        new ParticlesExample(out).play();
    }

    /// The engine: the records as structs, then the host array of sparks.
    static Engine newEngine() {
        return Engine.builder()
                .declareStruct(Vector.class)
                .declareStruct(Spark.class)
                .declareHostArray("particles", ScriptType.of(Spark.class))
                .build();
    }

    private void play() {
        vm.load(resource("particles/fireworks.script"));
        var burst = vm.function("fireworks", "burst", BurstCall.class);
        var frame = vm.function("fireworks", "frame", FrameCall.class);
        var glowing = vm.function("fireworks", "glowing", IntSupplier.class);
        var report = vm.function("fireworks", "report", Runnable.class);

        for (var frameNumber = 1; frameNumber <= FRAMES; frameNumber++) {
            for (var planned : BURSTS) {
                if (planned.frame() == frameNumber) {
                    out.println("A burst of " + planned.sparks() + " sparks at (" + planned.x() + ", " + planned.y()
                            + ").");
                    burst.burst(planned.x(), planned.y(), planned.sparks());
                }
            }
            frame.frame(FRAME_SECONDS);
            out.println("[" + frameNumber * FRAME_SECONDS + " s] " + flyingSparks() + "; " + glowing.getAsInt()
                    + " embers glow");
        }
        report.run();
    }

    /// Adds a flying spark in the first dead entry, or after the last one while the arrays have room, raising the
    /// length scripts see. Scripts call it as `emitter.spawn`, never inside a loop over `particles`.
    private boolean spawn(float x, float y, float vx, float vy) {
        var entry = 0;
        while (entry < length && flying[entry]) {
            entry++;
        }
        if (entry == CAPACITY) {
            return false;
        }
        positionsX[entry] = x;
        positionsY[entry] = y;
        velocitiesX[entry] = vx;
        velocitiesY[entry] = vy;
        flying[entry] = true;
        if (entry == length) {
            length++;
            sparks.setLength(length);
        }
        return true;
    }

    /// The sparks that fly, read from the host's own arrays, as `3 sparks fly: (0.10, 1.20) ...`.
    private String flyingSparks() {
        var positions = new ArrayList<String>();
        for (var entry = 0; entry < length; entry++) {
            if (flying[entry]) {
                positions.add(String.format(Locale.ROOT, "(%.2f, %.2f)", positionsX[entry], positionsY[entry]));
            }
        }
        if (positions.isEmpty()) {
            return "no spark flies";
        }
        return positions.size() + " sparks fly: " + String.join(" ", positions);
    }

    /// Returns the script `name` of the resources, its module named after the file alone: the example's folder
    /// (`mods/` in `mods/game.script`) only keeps the examples apart, so the module is `game`, not `mods.game`.
    private static Source resource(String name) {
        try (var input = ParticlesExample.class.getClassLoader().getResourceAsStream(name)) {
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

    /// The script's exported function `burst`, called through `vm.function`.
    public interface BurstCall {

        /// Queues the sparks of a burst, which the next frame adds to the host's.
        ///
        /// @param x where the burst is, horizontally
        /// @param y the burst's height
        /// @param sparks how many sparks it throws
        void burst(float x, float y, int sparks);
    }

    /// The script's exported function `frame`, called through `vm.function`.
    public interface FrameCall {

        /// Moves the sparks, merges the queued ones, and lets the embers fade.
        ///
        /// @param seconds the time since the last frame
        void frame(float seconds);
    }

    /// A burst of the show.
    ///
    /// @param frame the frame before which it happens
    /// @param x where it is, horizontally
    /// @param y its height
    /// @param sparks how many sparks it throws
    private record Burst(int frame, float x, float y, int sparks) {}
}
