package be.imgn.script;

import org.jspecify.annotations.Nullable;

/// Java classes, records and enums that the tests of [VmDefinitions] and of engines that show only exposed members
/// declare: public, in a public class.
public final class DefinitionsFixtures {

    private DefinitionsFixtures() {}

    /// A creature, the declared supertype of [Golem].
    public static class Creature {

        /// The hit points of a new creature.
        public static final int MAX_HP = 10;

        private final String kind;
        private int hp = MAX_HP;

        /// Creates a creature of the kind `kind`, with [#MAX_HP] hit points.
        public Creature(String kind) {
            this.kind = kind;
        }

        /// Returns the creature's name.
        public String name() {
            return kind;
        }

        /// Returns the creature's hit points.
        public int hp() {
            return hp;
        }

        /// Hurts the creature by `damage`.
        public void hurt(int damage) {
            hp -= damage;
        }

        /// Hurts the creature by `damage`, counted twice if `critical`.
        public void hurt(int damage, boolean critical) {
            hp -= critical ? 2 * damage : damage;
        }

        /// Returns the creature's companion, if it has one.
        public @Nullable Creature companion() {
            return null;
        }

        /// Returns the number of creatures of every kind.
        public static int census() {
            return 3;
        }

        /// Returns a secret a host keeps from scripts.
        public String secret() {
            return "hidden";
        }
    }

    /// A creature of stone, declared with its supertype.
    public static final class Golem extends Creature {

        /// Creates a golem.
        public Golem() {
            super("golem");
        }

        /// Returns the golem's weight.
        public float weight() {
            return 2.5f;
        }

        /// Returns the golem's weight in a Java type no script type maps.
        public double preciseWeight() {
            return 2.5;
        }

        /// Returns a token a script holds without reaching its members.
        public StringBuilder token() {
            return new StringBuilder("token");
        }
    }

    /// The stats of a creature, declared as a struct.
    ///
    /// @param hp the hit points
    /// @param speed the speed
    public record Stats(int hp, float speed) {}

    /// The temper of a creature, declared as a struct whose component is an enum.
    ///
    /// @param name the creature's name
    /// @param mood its mood
    public record Temper(String name, Mood mood) {}

    /// A point, mapped to the built-in `vec3`.
    ///
    /// @param x the first coordinate
    /// @param y the second coordinate
    /// @param z the third coordinate
    public record Point(float x, float y, float z) {}

    /// The mood of a creature, declared as a class: its constants are static fields.
    public enum Mood {
        /// Calm.
        CALM,
        /// Angry.
        ANGRY
    }

    /// An enum without a constant, which a host may still find by reflection and declare.
    public enum Omen {}

    /// The element of a spell, mapped to a script enum.
    public enum Element {
        /// Fire.
        FIRE,
        /// Ice.
        ICE
    }

    /// Counts the targets in an arc in front of the caster: a host interface whose method keeps its parameter names,
    /// the test sources being compiled with `-parameters`.
    public interface Arc {
        /// Returns the number of targets within `range` and `degrees`.
        int targetsInArc(float range, float degrees);
    }

    /// A generic interface that is not declared: javac adds a bridge `handle(Object)` to [CreatureHandler].
    ///
    /// @param <T> the type of the values handled
    public interface Handler<T> {
        /// Handles `value`.
        void handle(T value);
    }

    /// A declared class implementing [Handler] for [Creature].
    public static final class CreatureHandler implements Handler<Creature> {

        /// Creates a handler.
        public CreatureHandler() {}

        @Override
        public void handle(Creature creature) {}
    }
}
