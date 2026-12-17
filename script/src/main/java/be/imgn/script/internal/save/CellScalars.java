package be.imgn.script.internal.save;

import be.imgn.script.internal.runtime.support.BoolCell;
import be.imgn.script.internal.runtime.support.F32Cell;
import be.imgn.script.internal.runtime.support.I32Cell;
import be.imgn.script.internal.runtime.support.I64Cell;
import be.imgn.script.internal.runtime.support.ReferenceCell;
import be.imgn.script.internal.runtime.support.StringCell;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// The scalars of one variable: its cells, one per scalar of its type's layout, in layout order (milestone 4
/// design 7.6). The entry is always 0.
public final class CellScalars implements ScalarSource {

    private final List<Object> cells;

    /// Creates the scalars of the variable whose cells are `cells`, in layout order.
    public CellScalars(List<Object> cells) {
        this.cells = List.copyOf(cells);
    }

    @Override
    public int intAt(int slot, int entry) {
        return switch (cells.get(slot)) {
            case I32Cell cell -> cell.get();
            case BoolCell cell -> cell.get() ? 1 : 0;
            default -> throw notOfKind(slot, "an int");
        };
    }

    @Override
    public boolean boolAt(int slot, int entry) {
        return switch (cells.get(slot)) {
            case BoolCell cell -> cell.get();
            case I32Cell cell -> cell.get() != 0;
            default -> throw notOfKind(slot, "a bool");
        };
    }

    @Override
    public float floatAt(int slot, int entry) {
        if (cells.get(slot) instanceof F32Cell cell) {
            return cell.get();
        }
        throw notOfKind(slot, "a float");
    }

    @Override
    public long longAt(int slot, int entry) {
        if (cells.get(slot) instanceof I64Cell cell) {
            return cell.get();
        }
        throw notOfKind(slot, "a long");
    }

    @Override
    public @Nullable Object referenceAt(int slot, int entry) {
        return switch (cells.get(slot)) {
            case ReferenceCell cell -> cell.get();
            case StringCell cell -> cell.get();
            default -> throw notOfKind(slot, "a reference");
        };
    }

    private IllegalStateException notOfKind(int slot, String kind) {
        return new IllegalStateException("cannot save: the cell of scalar " + slot + " does not hold " + kind + ": "
                + cells.get(slot).getClass().getName());
    }
}
