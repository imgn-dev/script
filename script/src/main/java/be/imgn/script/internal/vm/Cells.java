package be.imgn.script.internal.vm;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.runtime.support.BoolCell;
import be.imgn.script.internal.runtime.support.F32Cell;
import be.imgn.script.internal.runtime.support.I32Cell;
import be.imgn.script.internal.runtime.support.I64Cell;
import be.imgn.script.internal.runtime.support.ReferenceCell;
import be.imgn.script.internal.runtime.support.StringCell;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.CoroutineType;
import be.imgn.script.internal.semantics.CountedType;
import be.imgn.script.internal.semantics.JavaClassType;
import be.imgn.script.internal.semantics.JavaPrimitiveType;
import be.imgn.script.internal.semantics.NeverType;
import be.imgn.script.internal.semantics.NullType;
import be.imgn.script.internal.semantics.NullableType;
import be.imgn.script.internal.semantics.OpaqueType;
import be.imgn.script.internal.semantics.OptionType;
import be.imgn.script.internal.semantics.ResultType;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.SubscriptionType;
import be.imgn.script.internal.semantics.SumType;
import be.imgn.script.internal.semantics.Type;
import org.jspecify.annotations.Nullable;

/// Creates the cells that hold module and global variables (design 2.3), and reads and writes them with boxed values
/// for the host.
public final class Cells {

    private Cells() {}

    /// Returns a new cell for a variable of type `type`, holding the type's neutral value: `null` for the Java
    /// reference types (milestone 3 design 7.3), and for the counted types, whose cell holds a storage
    /// (milestone 5 design 2.2) or a function value (milestone 6 design 2.4).
    public static Object newCell(Type type) {
        return switch (type) {
            case BuiltinType.I32 -> new I32Cell();
            case BuiltinType.I64 -> new I64Cell();
            case BuiltinType.F32 -> new F32Cell();
            case BuiltinType.BOOL -> new BoolCell();
            case BuiltinType.STRING -> new StringCell();
            case JavaClassType _, NullableType _, OpaqueType _, CountedType _, SubscriptionType _, CoroutineType _ ->
                new ReferenceCell();
            case BuiltinType.UNIT, BuiltinType.ERROR, NeverType.NEVER -> throw noCellFor(type);
            case JavaPrimitiveType _, NullType _, ResultType _ -> throw noCellFor(type);
            // A variable of a compound type has one cell per scalar of its layout (milestone 4 design 7.6).
            case StructType _, SumType _, OptionType _ -> throw noCellFor(type);
        };
    }

    /// Returns the value of `cell`, boxed; an object or `null` for a [ReferenceCell].
    public static @Nullable Object get(Object cell) {
        return switch (cell) {
            case I32Cell i32 -> i32.get();
            case I64Cell i64 -> i64.get();
            case F32Cell f32 -> f32.get();
            case BoolCell bool -> bool.get();
            case StringCell string -> string.get();
            case ReferenceCell reference -> reference.get();
            default -> throw notACell(cell);
        };
    }

    /// Sets the value of `cell` to `value`, a boxed value of the cell's type, checked by the caller: an object, or
    /// `null` for a nullable type, for a [ReferenceCell].
    public static void set(Object cell, @Nullable Object value) {
        switch (cell) {
            case I32Cell i32 -> i32.set((Integer) requireNonNull(value));
            case I64Cell i64 -> i64.set((Long) requireNonNull(value));
            case F32Cell f32 -> f32.set((Float) requireNonNull(value));
            case BoolCell bool -> bool.set((Boolean) requireNonNull(value));
            case StringCell string -> string.set((String) requireNonNull(value));
            case ReferenceCell reference -> reference.set(value);
            default -> throw notACell(cell);
        }
    }

    private static IllegalStateException noCellFor(Type type) {
        return new IllegalStateException("no cell for a variable of type " + type.displayName());
    }

    private static IllegalArgumentException notACell(Object object) {
        return new IllegalArgumentException("not a cell: " + object.getClass().getName());
    }
}
