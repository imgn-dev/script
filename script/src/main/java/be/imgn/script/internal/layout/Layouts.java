package be.imgn.script.internal.layout;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.java.HostLookups;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.CoroutineHandle;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.runtime.support.MapStorage;
import be.imgn.script.internal.runtime.support.Subscription;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.BuiltinVariants;
import be.imgn.script.internal.semantics.CollectionType;
import be.imgn.script.internal.semantics.CoroutineType;
import be.imgn.script.internal.semantics.CountedType;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.semantics.JavaClassType;
import be.imgn.script.internal.semantics.MapType;
import be.imgn.script.internal.semantics.NeverType;
import be.imgn.script.internal.semantics.NullableType;
import be.imgn.script.internal.semantics.OpaqueType;
import be.imgn.script.internal.semantics.OptionType;
import be.imgn.script.internal.semantics.ResultType;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.SubscriptionType;
import be.imgn.script.internal.semantics.SumType;
import be.imgn.script.internal.semantics.Type;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/// Computes the layout of every type (milestone 4 design 7.1), once per type: one instance serves one
/// compilation.
///
/// A scalar type has one scalar, whose path is empty; the unit type `()` has none, and so has `never`, whose
/// values are never made. An array or a list is one reference scalar, a `ColumnStorage`, and a map one
/// `MapStorage`, whatever their element types (milestone 5 design 2.2), so its layout never needs its
/// element's: recursion through a collection ends there. A function type is one reference scalar, a
/// `FunctionValue` (milestone 6 design 2.1), whatever its parameter and result types. A struct concatenates its
/// fields' layouts in declaration order, nested structs flattened, each scalar's path prefixed with its field's
/// name. A sum type, an `Option` (`Some(T) | None`) and a `Result` (`Ok(T) | Err(E)`) have an `int` tag, then
/// the union of their variants' layouts ([BuiltinVariants]) over per-kind pools: the `int` pool, the `float`
/// pool, the `long` pool, then one pool per reference class, in the order the classes first appear in the
/// variants. The *n*-th scalar of a kind (or class) of a variant takes slot *n* of that pool, and a pool has as many
/// slots as the variant that uses most.
///
/// The types must be valid: a type that contains itself would recurse forever, which the checker rules out
/// first. The recursion is as deep as types nest, which the checker bounds.
public final class Layouts {

    private static final String TAG_PATH = "tag";
    private static final String INT_SLOT_PREFIX = "int";
    private static final String FLOAT_SLOT_PREFIX = "float";
    private static final String LONG_SLOT_PREFIX = "long";
    private static final String REFERENCE_SLOT_PREFIX = "ref";
    private static final String PATH_SEPARATOR = "$";

    /// The JVM class of an array's or a list's only scalar (milestone 5 design 2.2).
    private static final ClassDesc COLUMN_STORAGE = describe(ColumnStorage.class);

    /// The JVM class of a map's only scalar (milestone 5 design 2.2).
    private static final ClassDesc MAP_STORAGE = describe(MapStorage.class);

    /// The JVM class of a function's only scalar (milestone 6 design 2.1).
    private static final ClassDesc FUNCTION_VALUE = describe(FunctionValue.class);
    private static final ClassDesc SUBSCRIPTION = describe(Subscription.class);

    /// The JVM class of a `Coroutine` handle's only scalar (milestone 10 design 2.5).
    private static final ClassDesc COROUTINE_HANDLE = describe(CoroutineHandle.class);

    /// The layouts computed so far. Only looked up, never iterated, so its order does not matter.
    private final Map<Type, Layout> layouts = new HashMap<>();

    /// Returns whether values of `type` are compound: made of scalars that lowering takes apart (milestone 4 design
    /// 7.5). Structs, sum types, `Option` and `Result` are; any other type has one scalar, or none (the unit type).
    public static boolean isCompound(Type type) {
        return type instanceof StructType
                || type instanceof SumType
                || type instanceof OptionType
                || type instanceof ResultType;
    }

    /// Returns the layout of `type`.
    ///
    /// @throws IllegalArgumentException if `type` has no layout: the error type, the type of `null` or a Java
    ///     primitive type
    public Layout layoutOf(Type type) {
        var known = layouts.get(type);
        if (known != null) {
            return known;
        }
        // Not computeIfAbsent: computing a layout computes the layouts of the types inside it, which adds to the map.
        var layout = computeLayout(type);
        layouts.put(type, layout);
        return layout;
    }

    /// Returns whether a value of `type` holds a counted scalar among its scalars (milestone 5 design 2.2,
    /// milestone 6 design F1): it is a collection or a function, or one of its fields or variants' pool slots
    /// is. A type without a layout holds none.
    public boolean holdsCounted(Type type) {
        if (type instanceof CountedType) {
            return true;
        }
        if (!isCompound(type)) {
            return false;
        }
        for (var scalar : layoutOf(type).scalars()) {
            if (scalar.type() instanceof CountedType) {
                return true;
            }
        }
        return false;
    }

    private Layout computeLayout(Type type) {
        return switch (type) {
            case StructType struct -> structLayout(struct);
            case SumType _, OptionType _, ResultType _ -> sumLayout(type, variantsOf(type));
            case BuiltinType.UNIT, NeverType.NEVER -> new Layout(type, List.of(), List.of());
            default -> new Layout(type, List.of(scalarOf(type)), List.of());
        };
    }

    /// Returns the only scalar of the scalar type `type`, with an empty path.
    private static Scalar scalarOf(Type type) {
        return switch (type) {
            case BuiltinType builtin -> builtinScalarOf(builtin);
            case JavaClassType(var declaredClass) ->
                new Scalar("", ScalarKind.REFERENCE, describe(HostLookups.carrierOf(declaredClass.javaClass())), type);
            case OpaqueType(var opaqueClass) ->
                new Scalar("", ScalarKind.REFERENCE, describe(HostLookups.carrierOf(opaqueClass)), type);
            case MapType _ -> new Scalar("", ScalarKind.REFERENCE, MAP_STORAGE, type);
            case CollectionType _ -> new Scalar("", ScalarKind.REFERENCE, COLUMN_STORAGE, type);
            case FunctionType _ -> new Scalar("", ScalarKind.REFERENCE, FUNCTION_VALUE, type);
            case SubscriptionType _, CoroutineType _ -> new Scalar("", ScalarKind.REFERENCE, handleClassOf(type), type);
            case NullableType(var base) ->
                new Scalar("", ScalarKind.REFERENCE, scalarOf(base).jvmClass(), type);
            default -> throw new IllegalArgumentException("no layout for the type " + type.displayName());
        };
    }

    /// Returns the only scalar of the built-in scalar type `type`, with an empty path.
    private static Scalar builtinScalarOf(BuiltinType type) {
        return switch (type) {
            case I32 -> new Scalar("", ScalarKind.INT, ConstantDescs.CD_int, type);
            case I64 -> new Scalar("", ScalarKind.LONG, ConstantDescs.CD_long, type);
            case BOOL -> new Scalar("", ScalarKind.INT, ConstantDescs.CD_boolean, type);
            case F32 -> new Scalar("", ScalarKind.FLOAT, ConstantDescs.CD_float, type);
            case STRING -> new Scalar("", ScalarKind.REFERENCE, ConstantDescs.CD_String, type);
            default -> throw new IllegalArgumentException("no layout for the type " + type.displayName());
        };
    }

    /// Returns the JVM class of a handle of type `type`: a subscription's (milestone 6 design 9.3) or a coroutine's
    /// (milestone 10 design 2.5).
    private static ClassDesc handleClassOf(Type type) {
        return type == SubscriptionType.SUBSCRIPTION ? SUBSCRIPTION : COROUTINE_HANDLE;
    }

    private Layout structLayout(StructType struct) {
        var scalars = new ArrayList<Scalar>();
        for (var field : struct.symbol().fields()) {
            for (var scalar : layoutOf(field.type()).scalars()) {
                var path = scalar.path().isEmpty() ? field.name() : field.name() + PATH_SEPARATOR + scalar.path();
                scalars.add(new Scalar(path, scalar.kind(), scalar.jvmClass(), scalar.type()));
            }
        }
        return new Layout(struct, scalars, List.of());
    }

    /// Returns the slots, in the layout of `type`, a sum type, an `Option` or a `Result`, that hold the scalars of
    /// field `fieldIndex` of its variant of tag `tag`, in their order.
    public List<Integer> fieldSlots(Type type, int tag, int fieldIndex) {
        var fieldTypes = variantsOf(type).get(tag).fieldTypes();
        var offset = 0;
        for (var index = 0; index < fieldIndex; index++) {
            offset += layoutOf(fieldTypes.get(index)).scalarCount();
        }
        var count = layoutOf(fieldTypes.get(fieldIndex)).scalarCount();
        return layoutOf(type).variants().get(tag).slots().subList(offset, offset + count);
    }

    /// Returns the variants of `type`, a sum type, an `Option` (`Some(T) | None`) or a `Result` (`Ok(T) | Err(E)`), in
    /// tag order.
    private static List<VariantShape> variantsOf(Type type) {
        var shapes = new ArrayList<VariantShape>();
        for (var tag = 0; tag < BuiltinVariants.variantCount(type); tag++) {
            var fieldTypes = new ArrayList<Type>();
            for (var field : BuiltinVariants.fieldsOf(type, tag)) {
                fieldTypes.add(field.type());
            }
            shapes.add(new VariantShape(BuiltinVariants.nameOf(type, tag), tag, fieldTypes));
        }
        return shapes;
    }

    /// Returns the layout of a sum type whose variants are `variants`, in tag order.
    private Layout sumLayout(Type type, List<VariantShape> variants) {
        var variantScalars = new ArrayList<List<Scalar>>();
        for (var variant : variants) {
            variantScalars.add(scalarsOf(variant));
        }
        var pools = Pools.of(variantScalars);
        var variantLayouts = new ArrayList<VariantLayout>();
        for (var index = 0; index < variants.size(); index++) {
            var variant = variants.get(index);
            variantLayouts.add(
                    new VariantLayout(variant.name(), variant.tag(), pools.slotsOf(variantScalars.get(index))));
        }
        return new Layout(type, pools.scalars(), variantLayouts);
    }

    /// Returns the scalars of a variant's own fields, in their order.
    private List<Scalar> scalarsOf(VariantShape variant) {
        var scalars = new ArrayList<Scalar>();
        for (var fieldType : variant.fieldTypes()) {
            scalars.addAll(layoutOf(fieldType).scalars());
        }
        return scalars;
    }

    private static ClassDesc describe(Class<?> type) {
        return type.describeConstable().orElseThrow();
    }

    /// A variant as the layout sees it: its name, its tag and the types of its fields.
    private record VariantShape(String name, int tag, List<Type> fieldTypes) {}

    /// The pools of a sum type's layout: how many slots each kind, and each reference class, needs.
    ///
    /// @param intSlots the size of the `int` pool
    /// @param floatSlots the size of the `float` pool
    /// @param longSlots the size of the `long` pool
    /// @param referencePools the reference pools, in the order their classes first appear in the variants
    private record Pools(int intSlots, int floatSlots, int longSlots, List<ReferencePool> referencePools) {

        /// The index of the first `int` pool slot, after the tag.
        private static final int FIRST_INT_SLOT = 1;

        Pools {
            referencePools = List.copyOf(referencePools);
        }

        /// Returns the pools that hold the scalars of every variant, `variantScalars` listing each variant's.
        static Pools of(List<List<Scalar>> variantScalars) {
            var intSlots = 0;
            var floatSlots = 0;
            var longSlots = 0;
            // Insertion order: the order in which the reference classes first appear.
            var referencePoolSizes = new LinkedHashMap<ClassDesc, Integer>();
            var referenceSlotTypes = new HashMap<ClassDesc, Type>();
            for (var scalars : variantScalars) {
                intSlots = Math.max(intSlots, count(scalars, ScalarKind.INT));
                floatSlots = Math.max(floatSlots, count(scalars, ScalarKind.FLOAT));
                longSlots = Math.max(longSlots, count(scalars, ScalarKind.LONG));
                var variantReferenceCounts = new HashMap<ClassDesc, Integer>();
                for (var scalar : scalars) {
                    if (scalar.kind() == ScalarKind.REFERENCE) {
                        var jvmClass = scalar.jvmClass();
                        var countSoFar = variantReferenceCounts.merge(jvmClass, 1, Integer::sum);
                        referencePoolSizes.merge(jvmClass, countSoFar, Math::max);
                        referenceSlotTypes.putIfAbsent(jvmClass, nullableFormOf(scalar.type()));
                    }
                }
            }
            var referencePools = new ArrayList<ReferencePool>();
            for (var entry : referencePoolSizes.entrySet()) {
                var jvmClass = entry.getKey();
                var slotType = requireNonNull(referenceSlotTypes.get(jvmClass));
                referencePools.add(new ReferencePool(jvmClass, slotType, entry.getValue()));
            }
            return new Pools(intSlots, floatSlots, longSlots, referencePools);
        }

        private static int count(List<Scalar> scalars, ScalarKind kind) {
            var count = 0;
            for (var scalar : scalars) {
                if (scalar.kind() == kind) {
                    count++;
                }
            }
            return count;
        }

        /// Returns the scalars of the layout: the tag, then the slots of each pool in order.
        List<Scalar> scalars() {
            var scalars = new ArrayList<Scalar>();
            scalars.add(new Scalar(TAG_PATH, ScalarKind.INT, ConstantDescs.CD_int, BuiltinType.I32));
            for (var slot = 0; slot < intSlots; slot++) {
                scalars.add(new Scalar(INT_SLOT_PREFIX + slot, ScalarKind.INT, ConstantDescs.CD_int, BuiltinType.I32));
            }
            for (var slot = 0; slot < floatSlots; slot++) {
                var path = FLOAT_SLOT_PREFIX + slot;
                scalars.add(new Scalar(path, ScalarKind.FLOAT, ConstantDescs.CD_float, BuiltinType.F32));
            }
            for (var slot = 0; slot < longSlots; slot++) {
                var path = LONG_SLOT_PREFIX + slot;
                scalars.add(new Scalar(path, ScalarKind.LONG, ConstantDescs.CD_long, BuiltinType.I64));
            }
            var referenceSlot = 0;
            for (var pool : referencePools) {
                for (var slot = 0; slot < pool.size(); slot++) {
                    var path = REFERENCE_SLOT_PREFIX + referenceSlot;
                    scalars.add(new Scalar(path, ScalarKind.REFERENCE, pool.jvmClass(), pool.slotType()));
                    referenceSlot++;
                }
            }
            return scalars;
        }

        /// Returns the index in the layout of the slot of each of `scalars`, a variant's own scalars in order.
        List<Integer> slotsOf(List<Scalar> scalars) {
            var nextIntSlot = FIRST_INT_SLOT;
            var nextFloatSlot = FIRST_INT_SLOT + intSlots;
            var nextReferenceSlots = new HashMap<ClassDesc, Integer>();
            var nextLongSlot = nextFloatSlot + floatSlots;
            var poolStart = nextLongSlot + longSlots;
            for (var pool : referencePools) {
                nextReferenceSlots.put(pool.jvmClass(), poolStart);
                poolStart += pool.size();
            }
            var slots = new ArrayList<Integer>();
            for (var scalar : scalars) {
                var slot = switch (scalar.kind()) {
                    case INT -> nextIntSlot++;
                    case FLOAT -> nextFloatSlot++;
                    case LONG -> nextLongSlot++;
                    case REFERENCE -> takeSlot(nextReferenceSlots, scalar.jvmClass());
                };
                slots.add(slot);
            }
            return slots;
        }

        /// Returns the next free slot of the pool of `jvmClass` in `nextSlots`, and moves it to the following slot.
        private static int takeSlot(Map<ClassDesc, Integer> nextSlots, ClassDesc jvmClass) {
            var slot = requireNonNull(nextSlots.get(jvmClass));
            nextSlots.put(jvmClass, slot + 1);
            return slot;
        }

        /// Returns the type of a reference pool slot holding values of `type`: nullable, since the variants
        /// that do not use the slot store `null` in it; a counted type, `Subscription` or `Coroutine`,
        /// which cannot be nullable, is kept as it is.
        private static Type nullableFormOf(Type type) {
            if (type instanceof CountedType
                    || type == SubscriptionType.SUBSCRIPTION
                    || type == CoroutineType.COROUTINE) {
                return type;
            }
            return new NullableType(NullableType.nonNullBase(type));
        }
    }

    /// A pool of reference slots, all of one JVM class.
    ///
    /// @param jvmClass the class of its slots
    /// @param slotType the script type of its slots: the nullable type of the class, the first counted type
    ///     of the class for a pool of storages or function values, or `Subscription`
    /// @param size its number of slots
    private record ReferencePool(ClassDesc jvmClass, Type slotType, int size) {}
}
