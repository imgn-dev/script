package be.imgn.script.internal.save;

import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.layout.ScalarKind;
import be.imgn.script.internal.runtime.support.CaptureLayout;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.vm.ModuleStateSchema;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// The scalars of a function value's captures, seen as one value whose fields are its lambda's logical
/// captures, in capture order (milestone 7 design 4.5): slot *k* is the *k*-th scalar of that value's layout,
/// found in the capture array of its kind by its name, the capture's name followed by the scalar's path for a
/// capture of a compound type (milestone 6 design 2.1). The entry is always 0.
final class CaptureScalars implements ScalarSource {

    private static final String PATH_SEPARATOR = "$";

    private final FunctionValue value;

    /// Each slot's kind.
    private final ScalarKind[] kinds;

    /// Each slot's index in the capture array of its kind.
    private final int[] indices;

    /// Creates the scalars of the captures of `value`, a value of a lambda whose logical captures are
    /// `captures`, with the layouts of `layouts`.
    ///
    /// @throws IllegalStateException if the value's capture layout lacks a scalar of a capture
    CaptureScalars(FunctionValue value, List<ModuleStateSchema.Capture> captures, Layouts layouts) {
        this.value = value;
        var scalarCount = 0;
        for (var capture : captures) {
            scalarCount += layouts.layoutOf(capture.type()).scalarCount();
        }
        this.kinds = new ScalarKind[scalarCount];
        this.indices = new int[scalarCount];
        var layout = value.slot().layout();
        var slot = 0;
        for (var capture : captures) {
            var compound = Layouts.isCompound(capture.type());
            for (var scalar : layouts.layoutOf(capture.type()).scalars()) {
                var name = compound ? capture.name() + PATH_SEPARATOR + scalar.path() : capture.name();
                kinds[slot] = scalar.kind();
                indices[slot] = indexOf(layout, scalar.kind(), name);
                slot++;
            }
        }
    }

    private static int indexOf(CaptureLayout layout, ScalarKind kind, String name) {
        var count = switch (kind) {
            case INT -> layout.intCount();
            case FLOAT -> layout.floatCount();
            case LONG -> layout.longCount();
            case REFERENCE -> layout.referenceCount();
        };
        for (var index = 0; index < count; index++) {
            var candidate = switch (kind) {
                case INT -> layout.intName(index);
                case FLOAT -> layout.floatName(index);
                case LONG -> layout.longName(index);
                case REFERENCE -> layout.referenceName(index);
            };
            if (candidate.equals(name)) {
                return index;
            }
        }
        throw new IllegalStateException("cannot save: the captures of a value of the function have no " + name);
    }

    @Override
    public int intAt(int slot, int entry) {
        requireKind(slot, ScalarKind.INT);
        return value.intCapture(indices[slot]);
    }

    @Override
    public boolean boolAt(int slot, int entry) {
        return intAt(slot, entry) != 0;
    }

    @Override
    public float floatAt(int slot, int entry) {
        requireKind(slot, ScalarKind.FLOAT);
        return value.floatCapture(indices[slot]);
    }

    @Override
    public long longAt(int slot, int entry) {
        requireKind(slot, ScalarKind.LONG);
        return value.longCapture(indices[slot]);
    }

    @Override
    public @Nullable Object referenceAt(int slot, int entry) {
        requireKind(slot, ScalarKind.REFERENCE);
        return value.referenceCapture(indices[slot]);
    }

    private void requireKind(int slot, ScalarKind kind) {
        if (kinds[slot] != kind) {
            throw new IllegalStateException("cannot save: capture scalar " + slot + " is not of kind " + kind);
        }
    }
}
