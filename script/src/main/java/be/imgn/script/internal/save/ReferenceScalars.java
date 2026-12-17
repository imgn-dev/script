package be.imgn.script.internal.save;

import org.jspecify.annotations.Nullable;

/// One reference as a source of one scalar: a subscription's handler, written as a leaf of its function type.
final class ReferenceScalars implements ScalarSource {

    private final @Nullable Object reference;

    ReferenceScalars(@Nullable Object reference) {
        this.reference = reference;
    }

    @Override
    public int intAt(int slot, int entry) {
        throw notAScalar();
    }

    @Override
    public boolean boolAt(int slot, int entry) {
        throw notAScalar();
    }

    @Override
    public float floatAt(int slot, int entry) {
        throw notAScalar();
    }

    @Override
    public long longAt(int slot, int entry) {
        throw notAScalar();
    }

    @Override
    public @Nullable Object referenceAt(int slot, int entry) {
        return reference;
    }

    private static IllegalStateException notAScalar() {
        return new IllegalStateException("cannot save: a reference read as a number");
    }
}
