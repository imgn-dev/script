package be.imgn.script.internal.java;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// A null-marked class with a nullable result, which the nullness tests load with a class loader of their own,
/// together with a JSpecify of its own or without JSpecify.
@NullMarked
public final class ForeignNullnessFixture {

    public ForeignNullnessFixture() {}

    public String surely() {
        return "surely";
    }

    public @Nullable String maybe() {
        return null;
    }
}
