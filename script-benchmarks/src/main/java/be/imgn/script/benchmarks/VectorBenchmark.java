package be.imgn.script.benchmarks;

import be.imgn.script.Engine;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.CompilerControl;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

/// `vec3` arithmetic in loops of 1000 steps, each against the same loop on [Vec3] records in Java:
///
/// - **loop**: a particle's integration under gravity (vector additions and scaling, `normalized`, `length`); the
///   same loop on `f32` locals in the script and on `float` locals in Java are references;
/// - **callSmall**: a loop calling a small function that returns a `vec3`, which returns two of its scalars in
///   return registers; the Java method is inlined and its record scalarised;
/// - **callLarge**: a loop calling a function returning a `vec3` whose body is larger than the JIT inlines; the Java
///   method is kept from being inlined, so its record escapes and is allocated.
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
public class VectorBenchmark {

    private static final int STEPS = 1000;

    private static final float DT = 0.01f;

    private static final float GRAVITY = -9.8f;

    private static final float VELOCITY_Y = 2.0f;

    private static final float VELOCITY_Z = 3.0f;

    private static final float HALF = 0.5f;

    private static final float QUARTER = 0.25f;

    private static final float EIGHTH = 0.125f;

    private static final float SIXTEENTH = 0.0625f;

    private static final float PACE = 0.001f;

    private static final String SCRIPT = """
            const DT = 0.01;

            export fn integrate(steps: i32) -> f32 {
                var position = vec3(0.0, 0.0, 0.0);
                var velocity = vec3(1.0, 2.0, 3.0);
                let gravity = vec3(0.0, -9.8, 0.0);
                var heading = 0.0;
                var travelled = 0.0;
                for i in 0..steps {
                    velocity += gravity * DT;
                    position += velocity * DT;
                    heading += velocity.normalized().y;
                    travelled += position.length();
                }
                return heading + travelled;
            }

            export fn integrateFloats(steps: i32) -> f32 {
                var px = 0.0;
                var py = 0.0;
                var pz = 0.0;
                var vx = 1.0;
                var vy = 2.0;
                var vz = 3.0;
                let gx = 0.0;
                let gy = -9.8;
                let gz = 0.0;
                var heading = 0.0;
                var travelled = 0.0;
                for i in 0..steps {
                    vx += gx * DT;
                    vy += gy * DT;
                    vz += gz * DT;
                    px += vx * DT;
                    py += vy * DT;
                    pz += vz * DT;
                    let speed = math.sqrt(vx * vx + vy * vy + vz * vz);
                    heading += if speed == 0.0 { vy } else { vy / speed };
                    travelled += math.sqrt(px * px + py * py + pz * pz);
                }
                return heading + travelled;
            }

            fn offset(origin: vec3, step: f32) -> vec3 {
                return origin + vec3(step, step * 0.5, -step);
            }

            export fn callSmall(steps: i32) -> f32 {
                var total = vec3(0.0, 0.0, 0.0);
                for i in 0..steps {
                    total = offset(total, f32(i));
                }
                return total.x + total.y + total.z;
            }

            fn blend(a: vec3, b: vec3, t: f32) -> vec3 {
                let forward = a.lerp(b, t);
                let back = b.lerp(a, t);
                let side = forward.cross(back);
                let up = side.cross(forward);
                let mixed = (forward + back) * 0.5 - up * t;
                let turned = mixed.cross(a) + side * 0.25;
                let pulled = turned.lerp(b, 0.5) - a * t;
                let pushed = pulled.cross(up) * 0.125 + back;
                let spread = pushed - forward + side * t;
                let folded = spread.cross(mixed) * 0.0625 + pulled;
                return (folded * 0.5 + a * 0.5).normalized();
            }

            export fn callLarge(steps: i32) -> f32 {
                var direction = vec3(1.0, 0.0, 0.0);
                let target = vec3(0.0, 1.0, 0.5);
                for i in 0..steps {
                    direction = blend(direction, target, f32(i) * 0.001);
                }
                return direction.x + direction.y + direction.z;
            }
            """;

    private final Loop integrate;

    private final Loop integrateFloats;

    private final Loop callSmall;

    private final Loop callLarge;

    // Not final, so that javac cannot fold it into the Java loops as a constant.
    private int steps = STEPS;

    /// Loads the script.
    public VectorBenchmark() {
        var vm = Scripts.loaded(Engine.create(), "vectors", SCRIPT);
        integrate = vm.function("vectors", "integrate", Loop.class);
        integrateFloats = vm.function("vectors", "integrateFloats", Loop.class);
        callSmall = vm.function("vectors", "callSmall", Loop.class);
        callLarge = vm.function("vectors", "callLarge", Loop.class);
    }

    /// The script's integration on `vec3` values.
    @Benchmark
    public float scriptLoop() {
        return integrate.run(steps);
    }

    /// The same integration on [Vec3] records in Java.
    @Benchmark
    public float javaLoop() {
        var position = new Vec3(0.0f, 0.0f, 0.0f);
        var velocity = new Vec3(1.0f, VELOCITY_Y, VELOCITY_Z);
        var gravity = new Vec3(0.0f, GRAVITY, 0.0f);
        var heading = 0.0f;
        var travelled = 0.0f;
        for (var i = 0; i < steps; i++) {
            velocity = velocity.plus(gravity.times(DT));
            position = position.plus(velocity.times(DT));
            heading += velocity.normalized().y();
            travelled += position.length();
        }
        return heading + travelled;
    }

    /// The script's integration on `f32` locals, a reference.
    @Benchmark
    public float scriptLoopFloats() {
        return integrateFloats.run(steps);
    }

    /// The same integration on `float` locals in Java, a reference.
    @Benchmark
    public float javaLoopFloats() {
        var px = 0.0f;
        var py = 0.0f;
        var pz = 0.0f;
        var vx = 1.0f;
        var vy = VELOCITY_Y;
        var vz = VELOCITY_Z;
        var gx = 0.0f;
        var gy = GRAVITY;
        var gz = 0.0f;
        var heading = 0.0f;
        var travelled = 0.0f;
        for (var i = 0; i < steps; i++) {
            vx += gx * DT;
            vy += gy * DT;
            vz += gz * DT;
            px += vx * DT;
            py += vy * DT;
            pz += vz * DT;
            var speed = (float) Math.sqrt(vx * vx + vy * vy + vz * vz);
            heading += speed == 0.0f ? vy : vy / speed;
            travelled += (float) Math.sqrt(px * px + py * py + pz * pz);
        }
        return heading + travelled;
    }

    /// The script loop calling a small function that returns a `vec3`.
    @Benchmark
    public float scriptCallSmall() {
        return callSmall.run(steps);
    }

    /// The same loop in Java, calling a static method that returns a [Vec3].
    @Benchmark
    public float javaCallSmall() {
        var total = new Vec3(0.0f, 0.0f, 0.0f);
        for (var i = 0; i < steps; i++) {
            total = offset(total, i);
        }
        return total.x() + total.y() + total.z();
    }

    /// The script loop calling a function returning a `vec3` that is too large to inline.
    @Benchmark
    public float scriptCallLarge() {
        return callLarge.run(steps);
    }

    /// The same loop in Java, calling a static method returning a [Vec3] that is not inlined.
    @Benchmark
    public float javaCallLarge() {
        var direction = new Vec3(1.0f, 0.0f, 0.0f);
        var target = new Vec3(0.0f, 1.0f, HALF);
        for (var i = 0; i < steps; i++) {
            direction = blend(direction, target, i * PACE);
        }
        return direction.x() + direction.y() + direction.z();
    }

    private static Vec3 offset(Vec3 origin, float step) {
        return origin.plus(new Vec3(step, step * HALF, -step));
    }

    @CompilerControl(CompilerControl.Mode.DONT_INLINE)
    private static Vec3 blend(Vec3 a, Vec3 b, float t) {
        var forward = a.lerp(b, t);
        var back = b.lerp(a, t);
        var side = forward.cross(back);
        var up = side.cross(forward);
        var mixed = forward.plus(back).times(HALF).minus(up.times(t));
        var turned = mixed.cross(a).plus(side.times(QUARTER));
        var pulled = turned.lerp(b, HALF).minus(a.times(t));
        var pushed = pulled.cross(up).times(EIGHTH).plus(back);
        var spread = pushed.minus(forward).plus(side.times(t));
        var folded = spread.cross(mixed).times(SIXTEENTH).plus(pulled);
        return folded.times(HALF).plus(a.times(HALF)).normalized();
    }

    /// The signature of the script functions.
    @FunctionalInterface
    public interface Loop {
        float run(int steps);
    }
}
