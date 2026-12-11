package be.imgn.script.benchmarks;

import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.NonNull;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

/// Loops over collections of structs, which the script keeps as structure-of-arrays columns, each against the same
/// loop over one Java array per column (a `float[]` or an `int[]`), what a game written for speed keeps:
///
/// - **update**: `for var p in particles { p.position += p.velocity * dt; }` over a script `Array` of 10,000
///   particles; Java over an array of mutable particle objects (the object-per-entity version) is reported;
/// - **hostUpdate**: the same loop over a host array, whose columns are the benchmark's own `float[]`s;
/// - **sum**: a loop without `var` summing one `f32` field of a struct of seven fields;
/// - **scale**: `for var x in xs { x *= 2.0; }` over an `Array<f32>`, which C2 vectorises in Java;
/// - **nbody**: the n-body loop over 1,000 bodies, a `for var` loop whose inner loop over the same list is live;
/// - **indexed**: `units[i].hp -= 1` in a range loop, each element resolved again at each step;
/// - **smallLoops**: a `for var` loop over each of 1,000 lists of four `f32`s, which pins each of them.
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
public class StructArrayBenchmark {

    private static final int COUNT = 10_000;

    private static final int BODIES = 1_000;

    private static final int GROUPS = 1_000;

    private static final int GROUP_SIZE = 4;

    private static final float SOFTENING = 0.01f;

    private static final float SPREAD = 0.001f;

    private static final float VELOCITY_Y = 2.0f;

    private static final float VELOCITY_Z = 3.0f;

    private static final float HEALTH = 100.0f;

    private static final int HEALTH_SPREAD = 7;

    private static final int GRID = 10;

    private static final int HIT_POINTS = 1_000_000;

    private static final String SCRIPT = """
            struct Particle { position: vec3, velocity: vec3 }

            struct Entity { x: f32, y: f32, z: f32, health: f32, armour: f32, level: i32, alive: bool }

            struct Body { position: vec3, velocity: vec3 }

            struct Unit { hp: i32, x: f32, y: f32 }

            var particles = makeParticles();
            var entities = makeEntities();
            var xs = Array.filled(10000, 1.0);
            var bodies = makeBodies();
            var units = List.filled(10000, Unit { hp: 1000000, x: 0.0, y: 0.0 });
            var groups = makeGroups();

            fn makeParticles() -> Array<Particle> {
                let still = vec3(0.0, 0.0, 0.0);
                var made = Array.filled(10000, Particle { position: still, velocity: still });
                for i, var p in made {
                    p.velocity = vec3(f32(i) * 0.001, 2.0, 3.0);
                }
                return made;
            }

            fn makeEntities() -> Array<Entity> {
                var made = Array.filled(10000, Entity {
                    x: 0.0, y: 0.0, z: 0.0, health: 0.0, armour: 0.0, level: 1, alive: true,
                });
                for i, var e in made {
                    e.health = 100.0 + f32(i % 7);
                }
                return made;
            }

            fn makeBodies() -> List<Body> {
                var made = List.filled(1000, Body { position: vec3(0.0, 0.0, 0.0), velocity: vec3(0.0, 0.0, 0.0) });
                for i, var b in made {
                    b.position = vec3(f32(i % 10), f32(i / 10 % 10), f32(i / (10 * 10)));
                }
                return made;
            }

            fn makeGroups() -> List<List<f32>> {
                var made: List<List<f32>> = [];
                for i in 0..1000 {
                    made.add([0.0, 1.0, 2.0, 3.0]);
                }
                return made;
            }

            export fn update(dt: f32) {
                for var p in particles {
                    p.position += p.velocity * dt;
                }
            }

            export fn hostUpdate(dt: f32) {
                for var p in swarm {
                    p.position += p.velocity * dt;
                }
            }

            export fn sum() -> f32 {
                var total = 0.0;
                for e in entities {
                    total += e.health;
                }
                return total;
            }

            export fn scale() {
                for var x in xs {
                    x *= 2.0;
                }
            }

            fn force(a: Body, b: Body) -> vec3 {
                let d = b.position - a.position;
                return d * (1.0 / (d.dot(d) + 0.01));
            }

            export fn nbody() {
                for var a in bodies {
                    for b in bodies {
                        a.velocity += force(a, b);
                    }
                }
            }

            export fn indexed() {
                for i in 0..units.length {
                    units[i].hp -= 1;
                }
            }

            export fn smallLoops() {
                for var group in groups {
                    for var x in group {
                        x += 1.0;
                    }
                }
            }
            """;

    private final Step update;

    private final Step hostUpdate;

    private final Total sum;

    private final Runnable scale;

    private final Runnable nbody;

    private final Runnable indexed;

    private final Runnable smallLoops;

    private final float[] positionsX = new float[COUNT];
    private final float[] positionsY = new float[COUNT];
    private final float[] positionsZ = new float[COUNT];
    private final float[] velocitiesX = new float[COUNT];
    private final float[] velocitiesY = new float[COUNT];
    private final float[] velocitiesZ = new float[COUNT];

    private final float[] hostPositionsX = new float[COUNT];
    private final float[] hostPositionsY = new float[COUNT];
    private final float[] hostPositionsZ = new float[COUNT];
    private final float[] hostVelocitiesX = new float[COUNT];
    private final float[] hostVelocitiesY = new float[COUNT];
    private final float[] hostVelocitiesZ = new float[COUNT];

    private final MovingParticle[] objects = new MovingParticle[COUNT];

    private final float[] health = new float[COUNT];

    private final float[] values = new float[COUNT];

    private final float[] bodyPositionsX = new float[BODIES];
    private final float[] bodyPositionsY = new float[BODIES];
    private final float[] bodyPositionsZ = new float[BODIES];
    private final float[] bodyVelocitiesX = new float[BODIES];
    private final float[] bodyVelocitiesY = new float[BODIES];
    private final float[] bodyVelocitiesZ = new float[BODIES];

    private final int[] hitPoints = new int[COUNT];

    private final float[][] groups = new float[GROUPS][];

    // Not final, so that the JIT cannot fold it into the loops as a constant.
    private float dt = SOFTENING;

    /// Loads the script, binds the host array of `hostUpdate` to its columns, and fills the Java arrays with what the
    /// script's collections hold.
    public StructArrayBenchmark() {
        var engine = Engine.builder()
                .mapRecord(Vec3.class, "vec3")
                .declareStruct(Swarming.class)
                .declareHostArray("swarm", ScriptType.of(Swarming.class))
                .build();
        var vm = engine.newVm(_ -> {});
        vm.hostArray("swarm")
                .bind(
                        COUNT,
                        hostPositionsX,
                        hostPositionsY,
                        hostPositionsZ,
                        hostVelocitiesX,
                        hostVelocitiesY,
                        hostVelocitiesZ);
        loadScript(vm);
        update = vm.function("structs", "update", Step.class);
        hostUpdate = vm.function("structs", "hostUpdate", Step.class);
        sum = vm.function("structs", "sum", Total.class);
        scale = vm.function("structs", "scale", Runnable.class);
        nbody = vm.function("structs", "nbody", Runnable.class);
        indexed = vm.function("structs", "indexed", Runnable.class);
        smallLoops = vm.function("structs", "smallLoops", Runnable.class);
        fillJavaArrays();
    }

    private static void loadScript(Vm vm) {
        vm.load(Source.of("structs.script", SCRIPT));
    }

    private void fillJavaArrays() {
        for (var i = 0; i < COUNT; i++) {
            velocitiesX[i] = i * SPREAD;
            velocitiesY[i] = VELOCITY_Y;
            velocitiesZ[i] = VELOCITY_Z;
            hostVelocitiesX[i] = i * SPREAD;
            hostVelocitiesY[i] = VELOCITY_Y;
            hostVelocitiesZ[i] = VELOCITY_Z;
            objects[i] = new MovingParticle(i * SPREAD, VELOCITY_Y, VELOCITY_Z);
            health[i] = HEALTH + i % HEALTH_SPREAD;
            values[i] = 1.0f;
            hitPoints[i] = HIT_POINTS;
        }
        for (var i = 0; i < BODIES; i++) {
            bodyPositionsX[i] = i % GRID;
            bodyPositionsY[i] = i / GRID % GRID;
            var layer = i / (GRID * GRID);
            bodyPositionsZ[i] = layer;
        }
        for (var i = 0; i < GROUPS; i++) {
            groups[i] = new float[GROUP_SIZE];
            for (var j = 0; j < GROUP_SIZE; j++) {
                groups[i][j] = j;
            }
        }
    }

    /// The script's `for var` loop over its `Array` of particles.
    @Benchmark
    public void scriptUpdate() {
        update.run(dt);
    }

    /// The same loop over six `float[]` columns in Java.
    @Benchmark
    public void javaUpdate() {
        update(positionsX, positionsY, positionsZ, velocitiesX, velocitiesY, velocitiesZ, dt);
    }

    /// The same loop over an array of mutable particle objects in Java, reported. It returns a coordinate of the last
    /// particle, a read that costs nothing measurable beside the loop, so that the positions are read in Java too.
    @Benchmark
    public float javaUpdateObjects() {
        var step = dt;
        for (var particle : objects) {
            particle.x += particle.velocityX * step;
            particle.y += particle.velocityY * step;
            particle.z += particle.velocityZ * step;
        }
        var last = objects[objects.length - 1];
        return last.x + last.y + last.z;
    }

    /// The script's `for var` loop over the host array bound to the benchmark's six `float[]`s.
    @Benchmark
    public void scriptHostUpdate() {
        hostUpdate.run(dt);
    }

    /// The same loop in Java over the same six `float[]`s.
    @Benchmark
    public void javaHostUpdate() {
        update(hostPositionsX, hostPositionsY, hostPositionsZ, hostVelocitiesX, hostVelocitiesY, hostVelocitiesZ, dt);
    }

    private static void update(
            float[] positionsX,
            float[] positionsY,
            float[] positionsZ,
            float[] velocitiesX,
            float[] velocitiesY,
            float[] velocitiesZ,
            float dt) {
        for (var i = 0; i < positionsX.length; i++) {
            positionsX[i] += velocitiesX[i] * dt;
            positionsY[i] += velocitiesY[i] * dt;
            positionsZ[i] += velocitiesZ[i] * dt;
        }
    }

    /// The script's loop without `var` summing one field of a struct of seven fields.
    @Benchmark
    public float scriptSum() {
        return sum.total();
    }

    /// The same sum over one `float[]` in Java.
    @Benchmark
    public float javaSum() {
        var total = 0.0f;
        for (var value : health) {
            total += value;
        }
        return total;
    }

    /// The script's `for var` loop doubling each `f32` of an `Array<f32>`.
    @Benchmark
    public void scriptScale() {
        scale.run();
    }

    /// The same loop over a `float[]` in Java, which C2 vectorises.
    @Benchmark
    public void javaScale() {
        var array = values;
        for (var i = 0; i < array.length; i++) {
            array[i] *= 2.0f;
        }
    }

    /// The script's n-body loop: a `for var` loop over the bodies with a live inner loop over the same list.
    @Benchmark
    public void scriptNbody() {
        nbody.run();
    }

    /// The same nested loops over `float[]` columns in Java.
    @Benchmark
    public void javaNbody() {
        var positionsX = bodyPositionsX;
        var positionsY = bodyPositionsY;
        var positionsZ = bodyPositionsZ;
        for (var a = 0; a < positionsX.length; a++) {
            for (var b = 0; b < positionsX.length; b++) {
                var dx = positionsX[b] - positionsX[a];
                var dy = positionsY[b] - positionsY[a];
                var dz = positionsZ[b] - positionsZ[a];
                var scale = 1.0f / (dx * dx + dy * dy + dz * dz + SOFTENING);
                bodyVelocitiesX[a] += dx * scale;
                bodyVelocitiesY[a] += dy * scale;
                bodyVelocitiesZ[a] += dz * scale;
            }
        }
    }

    /// The script's range loop decrementing `units[i].hp`.
    @Benchmark
    public void scriptIndexed() {
        indexed.run();
    }

    /// The same loop over an `int[]` in Java.
    @Benchmark
    public void javaIndexed() {
        var array = hitPoints;
        for (var i = 0; i < array.length; i++) {
            array[i] -= 1;
        }
    }

    /// The script's `for var` loop over each of 1,000 lists of four `f32`s.
    @Benchmark
    public void scriptSmallLoops() {
        smallLoops.run();
    }

    /// The same loops over 1,000 `float[]`s of four in Java.
    @Benchmark
    public void javaSmallLoops() {
        for (var group : groups) {
            for (var i = 0; i < group.length; i++) {
                group[i] += 1.0f;
            }
        }
    }

    /// A particle as one mutable object, the object-per-entity version of `update`.
    private static final class MovingParticle {

        private float x;
        private float y;
        private float z;
        private final float velocityX;
        private final float velocityY;
        private final float velocityZ;

        MovingParticle(float velocityX, float velocityY, float velocityZ) {
            this.velocityX = velocityX;
            this.velocityY = velocityY;
            this.velocityZ = velocityZ;
        }
    }

    /// The element type of the host array `swarm`, declared as a struct: a position and a velocity.
    ///
    /// @param position the particle's position
    /// @param velocity the particle's velocity
    public record Swarming(@NonNull Vec3 position, @NonNull Vec3 velocity) {}

    /// The signature of the script functions that take the time step.
    @FunctionalInterface
    public interface Step {
        void run(float dt);
    }

    /// The signature of the script function returning a sum.
    @FunctionalInterface
    public interface Total {
        float total();
    }
}
