package be.imgn.script.internal.patterns;

import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.BuiltinVariants;
import be.imgn.script.internal.semantics.FieldSymbol;
import be.imgn.script.internal.semantics.JavaClassType;
import be.imgn.script.internal.semantics.NullableType;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.SumType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.syntax.VariantForm;
import java.util.List;
import java.util.StringJoiner;
import org.jspecify.annotations.Nullable;

/// A value that no row of a matrix matches, as the usefulness algorithm finds it: a constructor of a column of type
/// `type` applied to witnesses of its arguments, or any value of the column.
///
/// It prints as a pattern (milestone 4 design 4.6): a struct or a variant with its relevant fields and `..`
/// (`Outcome.Hit { critical: false, .. }`), `Outcome.Heal(_)`, `None`, `null`, `Direction.WEST`, the smallest
/// uncovered `i32` value of an interval, a cell of a Java class as `Hero _` (`Token _` for the own instances of a
/// non-abstract sealed class; `Marker _` for a sealed type whose permitted struct record is uncovered, design 8.4),
/// and `_` for any value, `f32` and `string` values included. Printing recurses once per level of the type, which
/// the nesting limit of types bounds.
///
/// @param constructor the constructor, or `null` for any value of the column
/// @param type the type of the column
/// @param arguments the witnesses of the constructor's arguments, in order
record Witness(@Nullable Constructor constructor, Type type, List<Witness> arguments) {

    Witness {
        arguments = List.copyOf(arguments);
    }

    /// Returns the witness of any value of a column of type `type`.
    static Witness any(Type type) {
        return new Witness(null, type, List.of());
    }

    /// Returns whether this witness stands for any value of its column.
    boolean isAny() {
        return constructor == null;
    }

    /// Returns this witness written as a pattern.
    String toPattern() {
        var built = constructor;
        if (built == null) {
            return "_";
        }
        return switch (built) {
            case Constructor.Single _ -> structPattern();
            case Constructor.Tag(var tag) -> variantPattern(tag);
            case Constructor.BoolValue(var value) -> Boolean.toString(value);
            case Constructor.Interval(var low, var _) -> Integer.toString(low);
            case Constructor.Null _ -> "null";
            case Constructor.NonNull _ -> nonNullPattern();
            case Constructor.EnumConstant(var name) -> enumClassName() + "." + name;
            case Constructor.FloatValue _,
                    Constructor.LongInterval _,
                    Constructor.FloatInterval _,
                    Constructor.StringValue _,
                    Constructor.StringInterval _ -> "_";
            case Constructor.Cell(var cls) -> cls.scriptName() + " _";
        };
    }

    /// Returns a struct as `Point { x: 0, .. }`; `()`, whose one value no pattern names, as `_`.
    private String structPattern() {
        if (!(type instanceof StructType(var symbol))) {
            return "_";
        }
        return namedPattern(symbol.name(), symbol.fields());
    }

    /// Returns the variant of tag `tag` in the form it is declared in, with the path a script writes for it:
    /// `Outcome.Hit { .. }`, `Outcome.Heal(_)`, `Outcome.Miss`, `Some(_)`, `None`.
    private String variantPattern(int tag) {
        var fields = BuiltinVariants.fieldsOf(type, tag);
        String path;
        VariantForm form;
        if (type instanceof SumType(var symbol)) {
            var variant = symbol.variants().get(tag);
            path = symbol.name() + "." + variant.name();
            form = variant.form();
        } else {
            path = BuiltinVariants.nameOf(type, tag);
            form = fields.isEmpty() ? VariantForm.UNIT : VariantForm.POSITIONAL;
        }
        return switch (form) {
            case NAMED -> namedPattern(path, fields);
            case POSITIONAL -> positionalPattern(path);
            case UNIT -> path;
        };
    }

    /// Returns `path { field: pattern, .. }` with the fields whose witnesses are not any value, and `..` for the
    /// others, if any.
    private String namedPattern(String path, List<FieldSymbol> fields) {
        var joiner = new StringJoiner(", ", path + " { ", " }");
        var omitted = false;
        for (var index = 0; index < fields.size(); index++) {
            var argument = arguments.get(index);
            if (argument.isAny()) {
                omitted = true;
            } else {
                joiner.add(fields.get(index).name() + ": " + argument.toPattern());
            }
        }
        if (omitted) {
            joiner.add("..");
        }
        return joiner.toString();
    }

    private String positionalPattern(String path) {
        var joiner = new StringJoiner(", ", path + "(", ")");
        for (var argument : arguments) {
            joiner.add(argument.toPattern());
        }
        return joiner.toString();
    }

    /// Returns a non-null value: its argument's pattern, or a type pattern of the column's class when any non-null
    /// value will do (`Hero _`, `string _`), since `_` inside a pattern also matches `null` (design 4.3). An opaque
    /// type has no name to test, so its value prints as `_`.
    private String nonNullPattern() {
        var argument = arguments.getFirst();
        if (!argument.isAny()) {
            return argument.toPattern();
        }
        return switch (NullableType.nonNullBase(type)) {
            case JavaClassType(var declaredClass) -> declaredClass.scriptName() + " _";
            case BuiltinType builtin when builtin == BuiltinType.STRING -> builtin.displayName() + " _";
            default -> "_";
        };
    }

    private String enumClassName() {
        return NullableType.nonNullBase(type) instanceof JavaClassType(var declaredClass)
                ? declaredClass.scriptName()
                : type.displayName();
    }
}
