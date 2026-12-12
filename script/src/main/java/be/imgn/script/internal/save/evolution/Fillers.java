package be.imgn.script.internal.save.evolution;

import be.imgn.script.internal.compiler.CanonicalSyntax;
import be.imgn.script.internal.layout.ColumnLayout;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.layout.ScalarKind;
import be.imgn.script.internal.runtime.FunctionIdentity;
import be.imgn.script.internal.save.SlotProvider;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.CollectionType;
import be.imgn.script.internal.semantics.FieldSymbol;
import be.imgn.script.internal.semantics.FunctionSymbol;
import be.imgn.script.internal.semantics.LambdaSymbol;
import be.imgn.script.internal.semantics.MapType;
import be.imgn.script.internal.semantics.NullableType;
import be.imgn.script.internal.semantics.OptionType;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.semantics.ValueFunction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/// The values that fill a current field no saved field gives (milestone 7 design X4): its declared default, a
/// constant, else its type's **zero value**: `0`, `0.0`, `false`, `""`, `null` for a nullable type, `None`, the
/// empty constant of a collection, a struct of its fields' defaults or zero values. A sum type other than
/// `Option`, `Result`, a non-null Java type, a function type and `Subscription` have none. A value is given as
/// its scalars in its layout's order: an `Integer` for an `i32`, a tag or an `int` pool slot, a `Boolean` for a
/// `bool`, a `Float`, or a reference.
///
/// The walks follow current types, which the compiler bounds, so they may recurse.
final class Fillers {

    /// The tag of `None` in an `Option`.
    private static final int NONE_TAG = 1;

    private final Layouts layouts;
    private final SlotProvider provider;

    Fillers(Layouts layouts, SlotProvider provider) {
        this.layouts = layouts;
        this.provider = provider;
    }

    /// Returns the scalars of the zero value of `type`, or `null` if it has none.
    @Nullable
    Object @Nullable [] zero(Type type) {
        return switch (type) {
            case BuiltinType.I32 -> new Object[] {0};
            case BuiltinType.F32 -> new Object[] {0.0f};
            case BuiltinType.BOOL -> new Object[] {false};
            case BuiltinType.STRING -> new Object[] {""};
            case NullableType _ -> new Object[] {null};
            case CollectionType collection -> new Object[] {emptyStorage(collection)};
            case OptionType _ -> none(type);
            case StructType struct -> fieldsOf(struct.symbol().fields());
            default -> null;
        };
    }

    /// Returns the scalars of `None` of the `Option` type `type`: its tag, then neutral pool slots.
    private @Nullable Object[] none(Type type) {
        var scalars = layouts.layoutOf(type).scalars();
        var values = new Object[scalars.size()];
        values[0] = NONE_TAG;
        for (var index = 1; index < values.length; index++) {
            values[index] = neutral(scalars.get(index).kind());
        }
        return values;
    }

    /// Returns the neutral value of a scalar of `kind`: 0, 0.0 or `null`.
    static @Nullable Object neutral(ScalarKind kind) {
        return switch (kind) {
            case INT -> 0;
            case FLOAT -> 0.0f;
            case REFERENCE -> null;
        };
    }

    /// Returns the scalars of a struct whose fields are `fields`, each its default or its zero value, or `null` if
    /// one has neither.
    private @Nullable Object @Nullable [] fieldsOf(List<FieldSymbol> fields) {
        var scalars = new ArrayList<@Nullable Object>();
        for (var field : fields) {
            var value = defaultOrZero(field);
            if (value == null) {
                return null;
            }
            scalars.addAll(Arrays.asList(value));
        }
        return scalars.toArray();
    }

    /// Returns the scalars of the default of `field`, else of its type's zero value; `null` if it has neither.
    @Nullable
    Object @Nullable [] defaultOrZero(FieldSymbol field) {
        var value = field.hasDefault() ? field.defaultValue() : null;
        if (value != null) {
            var scalars = defaultScalars(value, field.type());
            if (scalars != null) {
                return scalars;
            }
        }
        return zero(field.type());
    }

    /// Returns the scalars of a folded default, or `null` for a form a default does not take.
    private @Nullable Object @Nullable [] defaultScalars(BoundExpression value, Type type) {
        return switch (value) {
            case BoundExpression.IntegerLiteral literal -> new Object[] {literal.value()};
            case BoundExpression.FloatLiteral literal -> new Object[] {literal.value()};
            case BoundExpression.BooleanLiteral literal -> new Object[] {literal.value()};
            case BoundExpression.StringLiteral literal -> new Object[] {literal.value()};
            case BoundExpression.NullLiteral _ -> new Object[] {null};
            case BoundExpression.EmptyCollection empty -> new Object[] {emptyStorage(empty.type())};
            case BoundExpression.FunctionConstant constant -> new Object[] {functionValue(constant.function())};
            case BoundExpression.CompoundConstant compound -> compoundScalars(compound);
            default -> type == BuiltinType.UNIT ? new Object[0] : null;
        };
    }

    private @Nullable Object[] compoundScalars(BoundExpression.CompoundConstant compound) {
        var scalars = compound.scalars();
        var values = new Object[scalars.size()];
        for (var index = 0; index < values.length; index++) {
            values[index] = switch (scalars.get(index)) {
                case BoundExpression.EmptyCollection empty -> emptyStorage(empty.type());
                case BoundExpression.FunctionConstant constant -> functionValue(constant.function());
                case null -> null;
                case Object scalar -> scalar;
            };
        }
        return values;
    }

    /// Returns the VM-wide empty constant of the collection type `type`.
    Object emptyStorage(CollectionType type) {
        return provider.emptyStorage(descriptorOf(type));
    }

    /// Returns the shape descriptor of the storages of the collection type `type`.
    String descriptorOf(CollectionType type) {
        var layout = type instanceof MapType map
                ? ColumnLayout.ofMap(map, layouts)
                : ColumnLayout.of(type.elementType(), layouts);
        return layout.descriptor();
    }

    /// Returns the installation constant of `function`, of a restoring module, or its global path's value.
    private Object functionValue(ValueFunction function) {
        return switch (function) {
            case FunctionSymbol named
            when named.globalPath() != null -> provider.pathValue(Objects.requireNonNull(named.globalPath()));
            case FunctionSymbol named -> provider.constantValue(identityOf(named));
            case LambdaSymbol lambda -> provider.constantValue(CanonicalSyntax.identityOf(lambda.module(), lambda));
        };
    }

    private static FunctionIdentity identityOf(FunctionSymbol function) {
        var module = Objects.requireNonNull(function.module(), "the module of a default's function");
        return CanonicalSyntax.identityOf(module, function);
    }

    /// Returns the scalars of `value`, a scalar host value (X9), as a value of `type`, or `null` if it is not one:
    /// an `Integer` for `i32`, a `Float` for `f32`, a `Boolean` for `bool`, a `String` for `string`, an instance
    /// of a Java type's class, or `null` for a nullable type.
    static @Nullable Object @Nullable [] hostScalar(@Nullable Object value, Type type) {
        var fits = switch (type) {
            case BuiltinType.I32 -> value instanceof Integer;
            case BuiltinType.F32 -> value instanceof Float;
            case BuiltinType.BOOL -> value instanceof Boolean;
            case BuiltinType.STRING -> value instanceof String;
            case NullableType(var base) -> value == null || hostScalar(value, base) != null;
            default -> isInstance(value, type);
        };
        return fits ? new Object[] {value} : null;
    }

    private static boolean isInstance(@Nullable Object value, Type type) {
        var javaClass = TypeMatcher.javaClassOf(type);
        return javaClass != null && javaClass.isInstance(value);
    }

    /// Returns whether `type` is a scalar type, whose values are scalar host values (X9).
    static boolean isScalar(Type type) {
        return type == BuiltinType.I32
                || type == BuiltinType.F32
                || type == BuiltinType.BOOL
                || type == BuiltinType.STRING
                || type instanceof NullableType
                || TypeMatcher.javaClassOf(type) != null;
    }

    /// Returns whether a scalar of the layout `scalarJvmClass` names is a `bool`, kept as a `Boolean`.
    static boolean isBool(ClassDesc scalarJvmClass) {
        return scalarJvmClass.equals(ConstantDescs.CD_boolean);
    }
}
