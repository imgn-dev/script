package be.imgn.script;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// The records of [ConcurrentVmsTest], which its engines declare.
public final class ConcurrentVmsFixtures {

    private ConcurrentVmsFixtures() {}

    /// A record mapped to `vec3`.
    @NullMarked
    public record Mark(float x, float y, float z) {}

    /// A record declared as the struct `Plot`: a text, a nested record and a nullable one.
    @NullMarked
    public record Plot(String label, Mark at, @Nullable Mark next) {}
}
