package be.imgn.script.internal.patterns;

import java.util.ArrayList;
import java.util.List;

/// A position in the scrutinee of a `match` or `if let` (Maranget, "Compiling pattern matching to good decision
/// trees", 2008): the steps from the scrutinee down to a value inside it, each into a field of a struct or of a
/// variant. A variant's field is only there when the value is that variant, so its step names the variant's tag
/// too. The non-null value of a nullable value is at the same position as the value.
///
/// [Occurrences#scalars] resolves an occurrence to the scalars of the scrutinee's layout that hold its value.
///
/// @param path the steps, from the scrutinee down; empty for the scrutinee itself
public record Occurrence(List<Step> path) {

    /// The scrutinee itself.
    public static final Occurrence SCRUTINEE = new Occurrence(List.of());

    public Occurrence {
        path = List.copyOf(path);
    }

    /// Returns the occurrence of field `index` of the struct at this occurrence.
    public Occurrence field(int index) {
        return then(new StructField(index));
    }

    /// Returns the occurrence of field `index` of the variant of tag `tag` of the value at this occurrence.
    public Occurrence variantField(int tag, int index) {
        return then(new VariantField(tag, index));
    }

    private Occurrence then(Step step) {
        var longer = new ArrayList<Step>(path.size() + 1);
        longer.addAll(path);
        longer.add(step);
        return new Occurrence(longer);
    }

    /// One step down into a value.
    public sealed interface Step {}

    /// Into field `index` of a struct, in declaration order.
    ///
    /// @param index the field's index
    public record StructField(int index) implements Step {}

    /// Into field `index`, in declaration order, of the variant of tag `tag` of a sum type, an `Option` or a
    /// `Result`.
    ///
    /// @param tag the variant's tag
    /// @param index the field's index
    public record VariantField(int tag, int index) implements Step {}
}
