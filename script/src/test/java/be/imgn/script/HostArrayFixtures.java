package be.imgn.script;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// The host types of [HostArrayTest]: the records and the class its engines declare, and a snippet interface.
public final class HostArrayFixtures {

    private HostArrayFixtures() {}

    /// A snippet that returns an `f32`.
    @FunctionalInterface
    public interface FloatSupplier {

        /// Runs the snippet.
        float get();
    }

    /// A 2D vector.
    public record Vector(float x, float y) {}

    /// A record with an `int` and a `boolean`.
    public record Cell(int count, boolean lit) {}

    /// The element type of the host array `particles`.
    public record Particle(Vector position, Vector velocity, boolean alive, Cell cell) {}

    /// A record with a string component.
    public record Labelled(String label, int value) {}

    /// A record with a component of a declared class.
    public record Owned(Owner owner) {}

    /// A record with a nullable record component.
    @NullMarked
    public record MaybeMoving(Vector position, @Nullable Vector velocity) {}

    /// A record without components.
    public record Nothing() {}

    /// A record with a component without components.
    public record Hollow(Nothing nothing, int value) {}

    /// A declared class.
    public static final class Owner {

        /// Creates an owner.
        public Owner() {}
    }
}
