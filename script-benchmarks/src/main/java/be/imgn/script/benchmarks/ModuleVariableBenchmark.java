package be.imgn.script.benchmarks;

import be.imgn.script.Engine;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

/// A loop of 1000 steps of `position += velocity` on two `vec3` module variables, which it reads and writes at each
/// step, against the same loop in Java on two `static` [Vec3] fields (a new record at each step), on six `static
/// float` fields, and on six [FloatCell] objects held in `static final` fields, which is how the generated code stores
/// the six scalars of the two module variables.
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
public class ModuleVariableBenchmark {

    private static final int STEPS = 1000;

    private static final float VELOCITY_X = 0.001f;

    private static final float VELOCITY_Y = 0.002f;

    private static final float VELOCITY_Z = 0.003f;

    private static final String SCRIPT = """
            var position = vec3(0.0, 0.0, 0.0);
            var velocity = vec3(0.001, 0.002, 0.003);

            export fn advance(steps: i32) -> f32 {
                position = vec3(0.0, 0.0, 0.0);
                for i in 0..steps {
                    position += velocity;
                }
                return position.x + position.y + position.z;
            }
            """;

    private static Vec3 position = new Vec3(0.0f, 0.0f, 0.0f);

    private static Vec3 velocity = new Vec3(VELOCITY_X, VELOCITY_Y, VELOCITY_Z);

    private static float positionX;

    private static float positionY;

    private static float positionZ;

    private static float velocityX = VELOCITY_X;

    private static float velocityY = VELOCITY_Y;

    private static float velocityZ = VELOCITY_Z;

    private static final FloatCell POSITION_X_CELL = new FloatCell(0.0f);

    private static final FloatCell POSITION_Y_CELL = new FloatCell(0.0f);

    private static final FloatCell POSITION_Z_CELL = new FloatCell(0.0f);

    private static final FloatCell VELOCITY_X_CELL = new FloatCell(VELOCITY_X);

    private static final FloatCell VELOCITY_Y_CELL = new FloatCell(VELOCITY_Y);

    private static final FloatCell VELOCITY_Z_CELL = new FloatCell(VELOCITY_Z);

    private final Loop advance;

    // Not final, so that javac cannot fold it into the Java loops as a constant.
    private int steps = STEPS;

    /// Loads the script.
    public ModuleVariableBenchmark() {
        advance = Scripts.loaded(Engine.create(), "moving", SCRIPT).function("moving", "advance", Loop.class);
    }

    /// The script loop on `vec3` module variables.
    @Benchmark
    public float script() {
        return advance.run(steps);
    }

    /// The same loop in Java on `static` [Vec3] fields.
    @Benchmark
    public float javaRecordFields() {
        position = new Vec3(0.0f, 0.0f, 0.0f);
        for (var i = 0; i < steps; i++) {
            position = position.plus(velocity);
        }
        return position.x() + position.y() + position.z();
    }

    /// The same loop in Java on `static float` fields.
    @Benchmark
    public float javaFloatFields() {
        positionX = 0.0f;
        positionY = 0.0f;
        positionZ = 0.0f;
        for (var i = 0; i < steps; i++) {
            positionX += velocityX;
            positionY += velocityY;
            positionZ += velocityZ;
        }
        return positionX + positionY + positionZ;
    }

    /// The same loop in Java on six cell objects, in the order the generated code runs it: each cell is a constant
    /// (a dynamic constant there, a `static final` field here), all six share one class and so one field, and each
    /// step computes the three sums before it stores them, the last component first.
    @Benchmark
    public float javaFloatCells() {
        POSITION_Z_CELL.set(0.0f);
        POSITION_Y_CELL.set(0.0f);
        POSITION_X_CELL.set(0.0f);
        for (var i = 0; i < steps; i++) {
            var x = POSITION_X_CELL.get() + VELOCITY_X_CELL.get();
            var y = POSITION_Y_CELL.get() + VELOCITY_Y_CELL.get();
            var z = POSITION_Z_CELL.get() + VELOCITY_Z_CELL.get();
            POSITION_Z_CELL.set(z);
            POSITION_Y_CELL.set(y);
            POSITION_X_CELL.set(x);
        }
        return POSITION_X_CELL.get() + POSITION_Y_CELL.get() + POSITION_Z_CELL.get();
    }

    /// The signature of the script function.
    @FunctionalInterface
    public interface Loop {
        float run(int steps);
    }

    /// A final class with one non-final `float` field and its accessors, the shape of the runtime's `f32` cell.
    public static final class FloatCell {

        private float value;

        /// Creates a cell holding `value`.
        ///
        /// @param value the initial value
        public FloatCell(float value) {
            this.value = value;
        }

        /// {@return the value}
        public float get() {
            return value;
        }

        /// Sets the value.
        ///
        /// @param newValue the value
        public void set(float newValue) {
            value = newValue;
        }
    }
}
