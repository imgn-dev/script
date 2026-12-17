package be.imgn.script.internal.runtime.support;

import be.imgn.script.internal.layout.Limits;
import java.util.Arrays;
import org.jspecify.annotations.Nullable;

/// The return registers of a VM (milestone 4 design 7.4): a script function whose result has more than one scalar
/// returns the first as its JVM result and writes the others here just before it returns; its caller reads them right
/// after the call. Register *k* of a kind holds the *k*-th scalar of that kind after the first scalar.
///
/// The VM creates one, and generated code loads it as a linkage entry. Generated code never touches the arrays: the
/// register's index is a constant operand of an accessor call. Reading a reference register clears it, so that no
/// host object stays reachable through it. A stack overflow can strike between a write and its read, so the host
/// entries clear every reference register when a trap or an exception leaves the VM ([#clearReferences()]).
public final class ReturnRegisters {

    private final int[] ints;
    private final long[] longs;
    private final float[] floats;
    private final @Nullable Object[] references;

    public ReturnRegisters() {
        ints = new int[Limits.REGISTER_COUNT];
        longs = new long[Limits.REGISTER_COUNT];
        floats = new float[Limits.REGISTER_COUNT];
        references = new Object[Limits.REGISTER_COUNT];
    }

    public void setInt(int register, int value) {
        ints[register] = value;
    }

    public int getInt(int register) {
        return ints[register];
    }

    public void setLong(int register, long value) {
        longs[register] = value;
    }

    public long getLong(int register) {
        return longs[register];
    }

    public void setFloat(int register, float value) {
        floats[register] = value;
    }

    public float getFloat(int register) {
        return floats[register];
    }

    public void setReference(int register, @Nullable Object value) {
        references[register] = value;
    }

    /// Returns the reference in `register` and clears the register.
    public @Nullable Object takeReference(int register) {
        var value = references[register];
        references[register] = null;
        return value;
    }

    /// Clears every reference register. Called by the host entries when a trap or an exception leaves the VM, never
    /// by generated code: it is not on the allowlist.
    public void clearReferences() {
        Arrays.fill(references, null);
    }
}
