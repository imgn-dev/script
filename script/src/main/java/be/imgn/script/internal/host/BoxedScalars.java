package be.imgn.script.internal.host;

import be.imgn.script.internal.save.ScalarSource;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// The scalars of one value, boxed, entry 0 only: a folded constant's, a call's arguments as the spread call of
/// a function's scalarised method takes them, or its result as the call and its return registers give it. Each
/// slot that is written holds the box of its JVM class (an `Integer`, a `Boolean` for a scalar whose class is
/// `boolean`, a `Float`, a `Long`) or a reference, and starts with the neutral value of that class, so that
/// every slot of a value is defined, as generated code defines it.
public final class BoxedScalars implements ScalarSource, ScalarSink {

    /// The neutral value of each primitive JVM class: what a scalar no value is written to holds.
    private static final Map<Class<?>, Object> NEUTRALS =
            Map.of(int.class, 0, boolean.class, false, float.class, 0.0f, long.class, 0L);

    private final @Nullable Object[] values;

    /// The JVM class of each slot; empty for scalars that are read only.
    private final Class<?>[] classes;

    private BoxedScalars(@Nullable Object[] values, Class<?>[] classes) {
        this.values = values;
        this.classes = classes;
    }

    /// Returns the scalars `scalars`, read only: an `Integer` for an `int` scalar or a tag, a `Boolean` or an
    /// `Integer` for a `bool`, a `Float`, a `Long`, or a reference; a folded constant's, or a call's result.
    public static BoxedScalars of(List<@Nullable Object> scalars) {
        return new BoxedScalars(scalars.toArray(), new Class<?>[0]);
    }

    /// Returns scalars of the JVM classes `classes`, in slot order, each holding the neutral value of its
    /// class.
    public static BoxedScalars neutral(List<Class<?>> classes) {
        var slotClasses = classes.toArray(new Class<?>[0]);
        var values = new @Nullable Object[slotClasses.length];
        for (var slot = 0; slot < slotClasses.length; slot++) {
            values[slot] = neutralOf(slotClasses[slot]);
        }
        return new BoxedScalars(values, slotClasses);
    }

    private static @Nullable Object neutralOf(Class<?> type) {
        return NEUTRALS.get(type);
    }

    /// Returns the boxed scalars, in slot order: a copy.
    public @Nullable Object[] values() {
        return values.clone();
    }

    /// Returns the number of slots.
    public int size() {
        return values.length;
    }

    @Override
    public int intAt(int slot, int entry) {
        return switch (values[slot]) {
            case Integer value -> value;
            case Boolean value -> value ? 1 : 0;
            case null, default -> throw notOfKind(slot, "an int");
        };
    }

    @Override
    public boolean boolAt(int slot, int entry) {
        return switch (values[slot]) {
            case Boolean value -> value;
            case Integer value -> value != 0;
            case null, default -> throw notOfKind(slot, "a bool");
        };
    }

    @Override
    public float floatAt(int slot, int entry) {
        if (values[slot] instanceof Float value) {
            return value;
        }
        throw notOfKind(slot, "a float");
    }

    @Override
    public long longAt(int slot, int entry) {
        if (values[slot] instanceof Long value) {
            return value;
        }
        throw notOfKind(slot, "a long");
    }

    @Override
    public @Nullable Object referenceAt(int slot, int entry) {
        return values[slot];
    }

    @Override
    public void setInt(int slot, int entry, int value) {
        values[slot] = classes[slot] == boolean.class ? (Object) (value != 0) : (Object) value;
    }

    @Override
    public void setBool(int slot, int entry, boolean value) {
        values[slot] = classes[slot] == boolean.class ? (Object) value : (Object) (value ? 1 : 0);
    }

    @Override
    public void setFloat(int slot, int entry, float value) {
        values[slot] = value;
    }

    @Override
    public void setLong(int slot, int entry, long value) {
        values[slot] = value;
    }

    @Override
    public void setReference(int slot, int entry, @Nullable Object value) {
        values[slot] = value;
    }

    private IllegalStateException notOfKind(int slot, String kind) {
        return new IllegalStateException("scalar " + slot + " does not hold " + kind + ": " + Arrays.toString(values));
    }
}
