package be.imgn.script.internal.layout;

import be.imgn.script.internal.semantics.Type;
import java.util.List;

/// The layout of a type (milestone 4 design 7.1): the ordered scalars a value of the type is made of.
///
/// @param type the type
/// @param scalars its scalars in layout order: the order of locals, parameters and return registers
/// @param variants for a sum type, an `Option` or a `Result`, its variants in tag order; empty for any other type
public record Layout(Type type, List<Scalar> scalars, List<VariantLayout> variants) {

    public Layout {
        scalars = List.copyOf(scalars);
        variants = List.copyOf(variants);
    }

    /// Returns the number of scalars.
    public int scalarCount() {
        return scalars.size();
    }

    /// Returns the number of JVM slots the scalars take as parameters or locals: two for a `long`, one for any
    /// other.
    public int slotCount() {
        return scalars.size() + kindCount(ScalarKind.LONG);
    }

    /// Returns the number of scalars of kind `kind`.
    public int kindCount(ScalarKind kind) {
        var count = 0;
        for (var scalar : scalars) {
            if (scalar.kind() == kind) {
                count++;
            }
        }
        return count;
    }
}
