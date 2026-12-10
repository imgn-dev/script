package be.imgn.script.benchmarks;

import be.imgn.script.Engine;
import java.util.Optional;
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

/// A loop of 1000 steps calling two functions whose results hold references, in reference return registers: one
/// returning an `Option<Hero>`, `Some` every other step, and one returning a sum type that holds a [Hero] or a
/// `string`; the loop matches both results. The Java version calls methods returning an `Optional<Hero>` and a
/// sealed interface of two records, and switches over the second.
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
public class ReturnBenchmark {

    private static final int STEPS = 1000;

    private static final int LEVEL = 7;

    private static final int HEARD_EVERY = 3;

    private static final String FOOTSTEPS = "footsteps";

    private static final String SCRIPT = """
            enum Sighting {
                Seen(Hero),
                Heard(string),
            }

            fn find(hero: Hero, step: i32) -> Option<Hero> {
                if step % 2 == 0 {
                    return Some(hero);
                }
                return None;
            }

            fn sight(hero: Hero, step: i32) -> Sighting {
                if step % 3 == 0 {
                    return Sighting.Heard("footsteps");
                }
                return Sighting.Seen(hero);
            }

            export fn references(hero: Hero, steps: i32) -> i32 {
                var total = 0;
                for i in 0..steps {
                    total += match find(hero, i) {
                        Some(found) => found.level(),
                        None => 1,
                    };
                    total += match sight(hero, i) {
                        Sighting.Seen(seen) => seen.level(),
                        Sighting.Heard(sound) => sound.length,
                    };
                }
                return total;
            }
            """;

    private final HeroLoop references;

    private final Hero hero = new Hero(LEVEL);

    // Not final, so that javac cannot fold it into the Java loop as a constant.
    private int steps = STEPS;

    /// Declares [Hero], then loads the script, which uses it.
    public ReturnBenchmark() {
        var engine = Engine.builder().declareClass(Hero.class).build();
        references = Scripts.loaded(engine, "returns", SCRIPT).function("returns", "references", HeroLoop.class);
    }

    /// The script loop.
    @Benchmark
    public int scriptReferences() {
        return references.run(hero, steps);
    }

    /// The same loop in Java.
    @Benchmark
    public int javaReferences() {
        var total = 0;
        for (var i = 0; i < steps; i++) {
            var found = find(hero, i);
            total += found.isPresent() ? found.get().level() : 1;
            total += switch (sight(hero, i)) {
                case Seen(var seen) -> seen.level();
                case Heard(var sound) -> sound.length();
            };
        }
        return total;
    }

    private static Optional<Hero> find(Hero hero, int step) {
        if (step % 2 == 0) {
            return Optional.of(hero);
        }
        return Optional.empty();
    }

    private static Sighting sight(Hero hero, int step) {
        if (step % HEARD_EVERY == 0) {
            return new Heard(FOOTSTEPS);
        }
        return new Seen(hero);
    }

    /// The signature of the script function.
    @FunctionalInterface
    public interface HeroLoop {
        int run(Hero hero, int steps);
    }

    /// What the Java version finds: a hero or a sound.
    public sealed interface Sighting permits Seen, Heard {}

    /// A hero seen.
    ///
    /// @param hero the hero
    public record Seen(Hero hero) implements Sighting {}

    /// A sound heard.
    ///
    /// @param sound the sound
    public record Heard(String sound) implements Sighting {}

    /// A Java object with a level, declared on the engine.
    public static final class Hero {

        private final int level;

        /// Creates a hero.
        ///
        /// @param level the level
        public Hero(int level) {
            this.level = level;
        }

        /// {@return the level}
        public int level() {
            return level;
        }
    }
}
