package be.imgn.script;

/// The host types of [EventsTest]: a declared class, a mapped record and the host interfaces of its raises.
public final class EventsFixtures {

    private EventsFixtures() {}

    /// A class the test engine declares, which an event takes.
    public static final class Target {

        private final String name;
        private int hp = 10;

        /// Creates a target named `name`.
        public Target(String name) {
            this.name = name;
        }

        /// Returns the target's name.
        public String name() {
            return name;
        }

        /// Returns the target's hit points.
        public int hp() {
            return hp;
        }

        /// Takes `amount` hit points away.
        public void damage(int amount) {
            hp -= amount;
        }
    }

    /// A record mapped to `vec3`, whose accessor `y` throws when `z` is [#BREAKING_Z].
    ///
    /// @param x the first coordinate
    /// @param y the second coordinate
    /// @param z the third coordinate
    public record Shaky(float x, float y, float z) {

        /// The value of `z` that breaks the accessor `y`.
        public static final float BREAKING_Z = 500.0f;

        /// Returns `y`, or throws when `z` is [#BREAKING_Z].
        @Override
        public float y() {
            if (z == BREAKING_Z) {
                throw new UnsupportedOperationException("y of a shaky record");
            }
            return y;
        }
    }

    /// Raises `tick`.
    public interface TickRaiser {
        void raise(float dt);
    }

    /// Raises `hit`.
    public interface HitRaiser {
        void raise(Target target, int damage);
    }

    /// Raises `player.moved`.
    public interface MoveRaiser {
        void raise(Shaky at);
    }

    /// Of the wrong parameter type for `tick`.
    public interface WrongTick {
        void raise(int dt);
    }

    /// With a result, which no event has.
    public interface ResultTick {
        int raise(float dt);
    }
}
