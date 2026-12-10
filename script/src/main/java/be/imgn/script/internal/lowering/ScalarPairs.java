package be.imgn.script.internal.lowering;

import be.imgn.script.internal.layout.VariantLayout;
import be.imgn.script.internal.semantics.BoundBinaryOperator;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.NullableType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayList;
import java.util.List;

/// The scalars of the two sides of an equality of compound values (milestone 4 design 7.5, rule 5), and the
/// comparisons of the pairs of scalars at the same slot of their layout. Every scalar is pure or has no effect
/// ([ScalarExpansion] stores them first otherwise), so a comparison may read a scalar more than once, or not at all.
final class ScalarPairs {

    private final List<Type> scalarTypes;
    private final List<BoundExpression> scalars;
    private final SourceSpan span;

    /// Pairs the scalars of two values whose scalars have the types `scalarTypes`: `scalars` holds the left value's,
    /// then the right value's.
    ScalarPairs(List<Type> scalarTypes, List<BoundExpression> scalars, SourceSpan span) {
        this.scalarTypes = scalarTypes;
        this.scalars = scalars;
        this.span = span;
    }

    /// Returns whether the two values are equal at every slot of `slots`: the comparisons of each pair, all
    /// evaluated, combined with an eager `&`; `true` without slots.
    BoundExpression allEqual(List<Integer> slots) {
        BoundExpression result = new BoundExpression.BooleanLiteral(true, span);
        for (var index = 0; index < slots.size(); index++) {
            var comparison = comparisonAt(slots.get(index));
            result = index == 0
                    ? comparison
                    : new BoundExpression.Binary(
                            BoundBinaryOperator.BOOL_EAGER_AND, result, comparison, BuiltinType.BOOL, span, span);
        }
        return result;
    }

    /// Returns whether two values of a sum type whose variants are `variants`, in tag order, are equal (design
    /// 2.3): their tags are, and so are the slots of the left value's variant, which a switch on its tag selects.
    /// Without fields in any variant, the tags alone decide; with a single variant, no switch is needed.
    BoundExpression sumEqual(List<VariantLayout> variants) {
        var tagsEqual = comparisonAt(0);
        var cases = new ArrayList<BoundExpression>();
        var anyFields = false;
        for (var variant : variants) {
            cases.add(allEqual(variant.slots()));
            anyFields |= !variant.slots().isEmpty();
        }
        if (!anyFields) {
            return tagsEqual;
        }
        var fieldsEqual = cases.size() == 1
                ? cases.getFirst()
                : new BoundExpression.SwitchValue(scalars.getFirst(), cases, BuiltinType.BOOL, span);
        return new BoundExpression.Binary(
                BoundBinaryOperator.BOOL_EAGER_AND, tagsEqual, fieldsEqual, BuiltinType.BOOL, span, span);
    }

    /// Returns the comparison of the two values' scalars at `slot`.
    private BoundExpression comparisonAt(int slot) {
        return new BoundExpression.Binary(
                equalityOf(scalarTypes.get(slot)),
                scalars.get(slot),
                scalars.get(scalarTypes.size() + slot),
                BuiltinType.BOOL,
                span,
                span);
    }

    /// Returns the `==` of a scalar of type `type`, as `docs/language/06-expressions.md` 6.3 defines it: IEEE for
    /// `f32`, content for `string`, identity for Java references.
    private static BoundBinaryOperator equalityOf(Type type) {
        if (type == BuiltinType.I32) {
            return BoundBinaryOperator.I32_EQUAL;
        }
        if (type == BuiltinType.BOOL) {
            return BoundBinaryOperator.BOOL_EQUAL;
        }
        if (type == BuiltinType.F32) {
            return BoundBinaryOperator.F32_EQUAL;
        }
        return stringOrReferenceEqualityOf(type);
    }

    private static BoundBinaryOperator stringOrReferenceEqualityOf(Type type) {
        if (type == BuiltinType.STRING) {
            return BoundBinaryOperator.STRING_EQUAL;
        }
        return type.equals(new NullableType(BuiltinType.STRING))
                ? BoundBinaryOperator.NULLABLE_STRING_EQUAL
                : BoundBinaryOperator.REFERENCE_EQUAL;
    }
}
