package be.imgn.script.internal.lowering;

import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.layout.VariantLayout;
import be.imgn.script.internal.semantics.BoundBinaryOperator;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundExpression.CollectionHelper;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.BuiltinVariants;
import be.imgn.script.internal.semantics.CollectionType;
import be.imgn.script.internal.semantics.NullableType;
import be.imgn.script.internal.semantics.StructType;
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
        var comparisons = new ArrayList<BoundExpression>();
        for (var slot : slots) {
            comparisons.add(comparisonAt(slot));
        }
        return allTrue(comparisons);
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

    /// Returns whether two values of `type`, which holds collections, are equal (milestone 5 design 1.6): field by
    /// field by their types, a collection by its type's `$equals$n`, and a sum type, an `Option` or a `Result` by
    /// its tags, then, when they are equal, the fields of the variant, selected by a switch on its tag. Comparing
    /// by type rather than by slot matters for collections: a pool slot of storages may hold collections of
    /// different types in different variants. The other comparisons are all evaluated, combined with an eager `&`,
    /// as milestone 4's `==` does; none has an effect.
    BoundExpression typedEqual(Type type, Layouts layouts) {
        var slots = new ArrayList<Integer>();
        for (var slot = 0; slot < scalarTypes.size(); slot++) {
            slots.add(slot);
        }
        return typedEqualAt(type, slots, layouts);
    }

    /// Returns whether the two values' parts of type `type`, whose scalars are at `slots` in the order of its
    /// layout, are equal. The recursion is as deep as types nest, which the checker bounds.
    private BoundExpression typedEqualAt(Type type, List<Integer> slots, Layouts layouts) {
        if (type instanceof CollectionType collection) {
            var slot = slots.getFirst();
            var operands = List.of(scalars.get(slot), scalars.get(scalarTypes.size() + slot));
            return new BoundExpression.HelperCall(CollectionHelper.EQUALS, collection, operands, span);
        }
        if (!layouts.holdsCounted(type)) {
            // A part without collections compares all its slots, unused slots of variants holding neutral values.
            return allEqual(slots);
        }
        if (type instanceof StructType struct) {
            var comparisons = new ArrayList<BoundExpression>();
            var offset = 0;
            for (var field : struct.symbol().fields()) {
                var count = layouts.layoutOf(field.type()).scalarCount();
                comparisons.add(typedEqualAt(field.type(), slots.subList(offset, offset + count), layouts));
                offset += count;
            }
            return allTrue(comparisons);
        }
        return typedSumEqual(type, slots, layouts);
    }

    /// Returns whether the two values' parts of `type`, a sum type, an `Option` or a `Result` holding collections,
    /// whose scalars are at `slots`, are equal: their tags, then the fields of the left one's variant.
    private BoundExpression typedSumEqual(Type type, List<Integer> slots, Layouts layouts) {
        var cases = new ArrayList<BoundExpression>();
        for (var tag = 0; tag < BuiltinVariants.variantCount(type); tag++) {
            var fields = BuiltinVariants.fieldsOf(type, tag);
            var comparisons = new ArrayList<BoundExpression>();
            for (var field = 0; field < fields.size(); field++) {
                var fieldSlots = new ArrayList<Integer>();
                for (var slot : layouts.fieldSlots(type, tag, field)) {
                    fieldSlots.add(slots.get(slot));
                }
                comparisons.add(typedEqualAt(fields.get(field).type(), fieldSlots, layouts));
            }
            cases.add(allTrue(comparisons));
        }
        var tag = slots.getFirst();
        var fieldsEqual = cases.size() == 1
                ? cases.getFirst()
                : new BoundExpression.SwitchValue(scalars.get(tag), cases, BuiltinType.BOOL, span);
        // The fields are compared only when the tags are equal: compared as the left variant's, a slot of the right
        // value of another variant may hold a collection of another type.
        return new BoundExpression.Binary(
                BoundBinaryOperator.BOOL_AND, comparisonAt(tag), fieldsEqual, BuiltinType.BOOL, span, span);
    }

    /// Returns `comparisons` combined with an eager `&`, all evaluated; `true` without any.
    private BoundExpression allTrue(List<BoundExpression> comparisons) {
        BoundExpression result = new BoundExpression.BooleanLiteral(true, span);
        for (var index = 0; index < comparisons.size(); index++) {
            result = index == 0
                    ? comparisons.get(index)
                    : new BoundExpression.Binary(
                            BoundBinaryOperator.BOOL_EAGER_AND,
                            result,
                            comparisons.get(index),
                            BuiltinType.BOOL,
                            span,
                            span);
        }
        return result;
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
        return switch (type) {
            case BuiltinType.I32 -> BoundBinaryOperator.I32_EQUAL;
            case BuiltinType.I64 -> BoundBinaryOperator.I64_EQUAL;
            case BuiltinType.BOOL -> BoundBinaryOperator.BOOL_EQUAL;
            case BuiltinType.F32 -> BoundBinaryOperator.F32_EQUAL;
            default -> stringOrReferenceEqualityOf(type);
        };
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
