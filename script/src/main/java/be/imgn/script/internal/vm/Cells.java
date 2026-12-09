package be.imgn.script.internal.vm;

import be.imgn.script.internal.runtime.support.BoolCell;
import be.imgn.script.internal.runtime.support.F32Cell;
import be.imgn.script.internal.runtime.support.I32Cell;
import be.imgn.script.internal.runtime.support.StringCell;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.Type;

/// Creates the cells that hold module and global variables (design 2.3), and reads and writes them with boxed values
/// for the host.
public final class Cells {

    private Cells() {}

    /// Returns a new cell for a variable of type `type`, holding the type's neutral value.
    public static Object newCell(Type type) {
        return switch (type) {
            case BuiltinType.I32 -> new I32Cell();
            case BuiltinType.F32 -> new F32Cell();
            case BuiltinType.BOOL -> new BoolCell();
            case BuiltinType.STRING -> new StringCell();
            case BuiltinType.UNIT, BuiltinType.ERROR ->
                throw new IllegalStateException("no cell for a variable of type " + type.displayName());
        };
    }

    /// Returns the value of `cell`, boxed.
    public static Object get(Object cell) {
        return switch (cell) {
            case I32Cell i32 -> i32.get();
            case F32Cell f32 -> f32.get();
            case BoolCell bool -> bool.get();
            case StringCell string -> string.get();
            default -> throw notACell(cell);
        };
    }

    /// Sets the value of `cell` to `value`, a boxed value of the cell's type.
    public static void set(Object cell, Object value) {
        switch (cell) {
            case I32Cell i32 -> i32.set((Integer) value);
            case F32Cell f32 -> f32.set((Float) value);
            case BoolCell bool -> bool.set((Boolean) value);
            case StringCell string -> string.set((String) value);
            default -> throw notACell(cell);
        }
    }

    private static IllegalArgumentException notACell(Object object) {
        return new IllegalArgumentException("not a cell: " + object.getClass().getName());
    }
}
