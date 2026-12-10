package be.imgn.script.benchmarks;

import be.imgn.script.Engine;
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

/// Loops of 1000 steps that each match a value, against the same loop in Java with a `switch`:
///
/// - **sum**: a `match` over a sum type of three variants built at each step, against record patterns over a sealed
///   interface of three records;
/// - **strings**: a `match` over `string` literals of the words a host object returns, against a `switch` on the
///   `String`;
/// - **types**: a `match` with type patterns over the three classes [BenchCircle], [BenchSquare] and
///   [BenchTriangle], declared on the engine, which the sealed interface [BenchShape] permits, against a `switch`
///   with type patterns over the same classes.
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
public class MatchBenchmark {

    private static final int STEPS = 1000;

    private static final int KINDS = 3;

    private static final float PI = 3.0f;

    private static final float HEIGHT = 2.0f;

    private static final int ATTACK_COST = 3;

    private static final int FLEE_COST = 5;

    private static final int CIRCLE_FACTOR = 3;

    private static final int SQUARE_FACTOR = 4;

    private static final String SCRIPT = """
            enum Shape {
                Circle(f32),
                Square(f32),
                Rectangle { width: f32, height: f32 },
            }

            fn area(shape: Shape) -> f32 {
                return match shape {
                    Shape.Circle(radius) => 3.0 * radius * radius,
                    Shape.Square(side) => side * side,
                    Shape.Rectangle { width, height } => width * height,
                };
            }

            export fn sum(steps: i32) -> f32 {
                var total = 0.0;
                for i in 0..steps {
                    let size = f32(i);
                    let shape = match i % 3 {
                        0 => Shape.Circle(size),
                        1 => Shape.Square(size),
                        _ => Shape.Rectangle { width: size, height: 2.0 },
                    };
                    total += area(shape);
                }
                return total;
            }

            fn cost(command: string) -> i32 {
                return match command {
                    "attack" => 3,
                    "defend" => 2,
                    "flee" => 5,
                    "rest" => 1,
                    _ => 0,
                };
            }

            export fn strings(words: BenchWords, steps: i32) -> i32 {
                var total = 0;
                for i in 0..steps {
                    total += cost(words.at(i));
                }
                return total;
            }

            fn size(shape: BenchShape) -> i32 {
                return match shape {
                    BenchCircle circle => circle.radius() * 3,
                    BenchSquare square => square.side() * 4,
                    BenchTriangle triangle => triangle.base() * 2,
                };
            }

            export fn types(shapes: BenchShapes, steps: i32) -> i32 {
                var total = 0;
                for i in 0..steps {
                    total += size(shapes.at(i));
                }
                return total;
            }
            """;

    private final Loop sum;

    private final WordLoop strings;

    private final ShapeLoop types;

    private final BenchWords words = new BenchWords();

    private final BenchShapes shapes = new BenchShapes();

    // Not final, so that javac cannot fold it into the Java loops as a constant.
    private int steps = STEPS;

    /// Declares the host classes, then loads the script, which uses them.
    public MatchBenchmark() {
        var engine = Engine.builder()
                .declareClass(BenchWords.class)
                .declareClass(BenchShapes.class)
                .declareClass(BenchShape.class)
                .declareClass(BenchCircle.class)
                .declareClass(BenchSquare.class)
                .declareClass(BenchTriangle.class)
                .build();
        var vm = Scripts.loaded(engine, "matches", SCRIPT);
        sum = vm.function("matches", "sum", Loop.class);
        strings = vm.function("matches", "strings", WordLoop.class);
        types = vm.function("matches", "types", ShapeLoop.class);
    }

    /// The script's `match` over a sum type.
    @Benchmark
    public float scriptSum() {
        return sum.run(steps);
    }

    /// The same loop in Java, with record patterns over a sealed interface.
    @Benchmark
    public float javaSum() {
        var total = 0.0f;
        for (var i = 0; i < steps; i++) {
            float size = i;
            Shape shape = switch (i % KINDS) {
                case 0 -> new Circle(size);
                case 1 -> new Square(size);
                default -> new Rectangle(size, HEIGHT);
            };
            total += area(shape);
        }
        return total;
    }

    /// The script's `match` over `string` literals.
    @Benchmark
    public int scriptStrings() {
        return strings.run(words, steps);
    }

    /// The same loop in Java, with a `switch` on the `String`.
    @Benchmark
    public int javaStrings() {
        var total = 0;
        for (var i = 0; i < steps; i++) {
            total += cost(words.at(i));
        }
        return total;
    }

    /// The script's `match` with type patterns.
    @Benchmark
    public int scriptTypes() {
        return types.run(shapes, steps);
    }

    /// The same loop in Java, with a `switch` with type patterns.
    @Benchmark
    public int javaTypes() {
        var total = 0;
        for (var i = 0; i < steps; i++) {
            total += size(shapes.at(i));
        }
        return total;
    }

    private static float area(Shape shape) {
        return switch (shape) {
            case Circle(var radius) -> PI * radius * radius;
            case Square(var side) -> side * side;
            case Rectangle(var width, var height) -> width * height;
        };
    }

    private static int cost(String command) {
        return switch (command) {
            case "attack" -> ATTACK_COST;
            case "defend" -> 2;
            case "flee" -> FLEE_COST;
            case "rest" -> 1;
            default -> 0;
        };
    }

    private static int size(BenchShape shape) {
        return switch (shape) {
            case BenchCircle circle -> circle.radius() * CIRCLE_FACTOR;
            case BenchSquare square -> square.side() * SQUARE_FACTOR;
            case BenchTriangle triangle -> triangle.base() * 2;
        };
    }

    /// The signature of the script function over a sum type.
    @FunctionalInterface
    public interface Loop {
        float run(int steps);
    }

    /// The signature of the script function over words.
    @FunctionalInterface
    public interface WordLoop {
        int run(BenchWords words, int steps);
    }

    /// The signature of the script function over shapes.
    @FunctionalInterface
    public interface ShapeLoop {
        int run(BenchShapes shapes, int steps);
    }

    /// The Java form of the script's sum type.
    public sealed interface Shape permits Circle, Square, Rectangle {}

    /// A circle.
    ///
    /// @param radius the radius
    public record Circle(float radius) implements Shape {}

    /// A square.
    ///
    /// @param side the length of a side
    public record Square(float side) implements Shape {}

    /// A rectangle.
    ///
    /// @param width the width
    /// @param height the height
    public record Rectangle(float width, float height) implements Shape {}

    /// A shape, declared on the engine; it permits three classes, each declared on the engine.
    public sealed interface BenchShape permits BenchCircle, BenchSquare, BenchTriangle {}

    /// A circle, declared on the engine.
    public static final class BenchCircle implements BenchShape {

        private final int radius;

        /// Creates a circle.
        ///
        /// @param radius the radius
        public BenchCircle(int radius) {
            this.radius = radius;
        }

        /// {@return the radius}
        public int radius() {
            return radius;
        }
    }

    /// A square, declared on the engine.
    public static final class BenchSquare implements BenchShape {

        private final int side;

        /// Creates a square.
        ///
        /// @param side the length of a side
        public BenchSquare(int side) {
            this.side = side;
        }

        /// {@return the length of a side}
        public int side() {
            return side;
        }
    }

    /// A triangle, declared on the engine.
    public static final class BenchTriangle implements BenchShape {

        private final int base;

        /// Creates a triangle.
        ///
        /// @param base the length of its base
        public BenchTriangle(int base) {
            this.base = base;
        }

        /// {@return the length of its base}
        public int base() {
            return base;
        }
    }

    /// The shapes the loops match, in a fixed mixed order, declared on the engine. The result of [#at(int)] is
    /// annotated `@NonNull`: outside a null-marked scope, the engine reads a result without annotation as nullable.
    public static final class BenchShapes {

        private static final BenchShape[] SHAPES = {
            new BenchCircle(1),
            new BenchSquare(2),
            new BenchTriangle(3),
            new BenchSquare(4),
            new BenchCircle(5),
            new BenchTriangle(6),
            new BenchTriangle(7),
            new BenchCircle(8)
        };

        /// Creates the shapes.
        public BenchShapes() {}

        /// {@return the shape at `index`, modulo the number of shapes}
        ///
        /// @param index a non-negative index
        public @NonNull BenchShape at(int index) {
            return SHAPES[index % SHAPES.length];
        }
    }

    /// The words the loops match, in a fixed order, declared on the engine. The result of [#at(int)] is annotated
    /// `@NonNull`: outside a null-marked scope, the engine reads a result without annotation as nullable.
    public static final class BenchWords {

        private static final String[] WORDS = {"attack", "rest", "flee", "talk", "defend", "attack", "look", "flee"};

        /// Creates the words.
        public BenchWords() {}

        /// {@return the word at `index`, modulo the number of words}
        ///
        /// @param index a non-negative index
        public @NonNull String at(int index) {
            return WORDS[index % WORDS.length];
        }
    }
}
