package be.imgn.script.internal.layout;

import be.imgn.script.internal.semantics.BuiltinVariants;
import be.imgn.script.internal.semantics.FieldSymbol;
import be.imgn.script.internal.semantics.OptionType;
import be.imgn.script.internal.semantics.ResultType;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.SumType;
import be.imgn.script.internal.semantics.Type;
import java.util.ArrayList;
import java.util.List;

/// The layout of a type a module declares, as the compilation result records it (milestone 4 design 7.1), or of
/// the elements of a collection (milestone 5 design 4.2): which scalars hold each field, and for a sum type, an
/// `Option` or a `Result`, each variant's tag. Values are rebuilt from it by field and variant names, never by
/// slot alone: a module's state schema keeps the layout of each type it declares, for restores and reloads
/// (milestone 7 design 7.3). Inspecting a VM walks values by their semantic types instead (milestone 9 design 2.3).
///
/// @param typeName the type's name
/// @param fields for a struct, its fields in declaration order; empty for the others
/// @param variants for a sum type, an `Option` or a `Result`, its variants in tag order; empty for a struct
public record LayoutDescription(String typeName, List<FieldDescription> fields, List<VariantDescription> variants) {

    public LayoutDescription {
        fields = List.copyOf(fields);
        variants = List.copyOf(variants);
    }

    /// Returns the description of `type`, a struct, a sum type, an `Option` or a `Result`, whose layouts `layouts`
    /// computes.
    ///
    /// @throws IllegalArgumentException if `type` is none of them
    public static LayoutDescription of(Type type, Layouts layouts) {
        return switch (type) {
            case StructType struct ->
                new LayoutDescription(
                        struct.displayName(), describeFields(struct.symbol().fields(), layouts), List.of());
            case SumType _, OptionType _, ResultType _ -> describeSumType(type, layouts);
            default -> throw new IllegalArgumentException("not a struct or a sum type: " + type.displayName());
        };
    }

    /// Returns where `fields` are kept when their scalars are laid out one after the other from slot 0.
    private static List<FieldDescription> describeFields(List<FieldSymbol> fields, Layouts layouts) {
        var descriptions = new ArrayList<FieldDescription>();
        var slot = 0;
        for (var field : fields) {
            var slots = new ArrayList<Integer>();
            for (var index = 0; index < layouts.layoutOf(field.type()).scalarCount(); index++) {
                slots.add(slot);
                slot++;
            }
            descriptions.add(new FieldDescription(field.name(), slots));
        }
        return descriptions;
    }

    /// A variant's fields take the pool slots its [VariantLayout] lists, in their order: each field takes as many as it
    /// has scalars.
    private static LayoutDescription describeSumType(Type sum, Layouts layouts) {
        var variantLayouts = layouts.layoutOf(sum).variants();
        var variants = new ArrayList<VariantDescription>();
        for (var tag = 0; tag < BuiltinVariants.variantCount(sum); tag++) {
            var variantSlots = variantLayouts.get(tag).slots();
            var positions = describeFields(BuiltinVariants.fieldsOf(sum, tag), layouts);
            var fields = new ArrayList<FieldDescription>();
            for (var position : positions) {
                var slots = new ArrayList<Integer>();
                for (var index : position.slots()) {
                    slots.add(variantSlots.get(index));
                }
                fields.add(new FieldDescription(position.name(), slots));
            }
            variants.add(new VariantDescription(BuiltinVariants.nameOf(sum, tag), tag, fields));
        }
        return new LayoutDescription(sum.displayName(), List.of(), variants);
    }
}
