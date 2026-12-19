package be.imgn.script.internal.host;

import be.imgn.script.internal.host.HostForm.AnyRecordForm;
import be.imgn.script.internal.host.HostForm.EnumForm;
import be.imgn.script.internal.host.HostForm.MapForm;
import be.imgn.script.internal.host.HostForm.OptionForm;
import be.imgn.script.internal.host.HostForm.RecordForm;
import be.imgn.script.internal.host.HostForm.ScalarForm;
import be.imgn.script.internal.host.HostForm.SequenceForm;
import be.imgn.script.internal.java.HostLookups;
import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.layout.ColumnLayout;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.semantics.ArrayType;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.JavaClassType;
import be.imgn.script.internal.semantics.ListType;
import be.imgn.script.internal.semantics.MapType;
import be.imgn.script.internal.semantics.NullableType;
import be.imgn.script.internal.semantics.OptionType;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.SumType;
import be.imgn.script.internal.semantics.SumTypeSymbol;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.semantics.TypeOrigin;
import java.lang.invoke.MethodHandleInfo;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodType;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.SequencedCollection;
import java.util.SequencedMap;
import java.util.function.IntFunction;

/// Builds the [HostForm] of a script type as the host declares it in Java (design 5.19): the class or generic
/// type of an interface method's parameter or result, of a host function's parameter, or the class the host
/// reads a value as. `Object` asks for the **default form**: a box, a string, the primary record of a struct,
/// the mapped Java enum or else the variant's name, an [Optional], an unmodifiable [List] for an array or a
/// list, an unmodifiable [SequencedMap] for a map.
///
/// A builder serves the types of one engine; it keeps no state but layouts and is used on one thread.
public final class HostForms {

    /// The direction a value crosses.
    public enum Direction {
        /// From a script to the host: a result, a value read, a host function's argument.
        TO_HOST,
        /// From the host to a script: an argument of an exported function.
        TO_SCRIPT
    }

    private final JavaClasses classes;
    private final Layouts layouts = new Layouts();

    /// Creates a builder of the forms of the types of an engine whose classes and records are `classes`.
    public HostForms(JavaClasses classes) {
        this.classes = classes;
    }

    /// Returns the form of `type` as the Java type `javaType`, crossing in `direction`.
    ///
    /// @throws IllegalArgumentException if a value of `type` cannot cross in `direction`, or not as `javaType`,
    ///     with the reason
    public HostForm of(Type type, java.lang.reflect.Type javaType, Direction direction) {
        return formOf(type, javaType, direction, type, javaType);
    }

    /// Returns the form of `type`, part of `whole` which crosses as `wholeJavaType`, as the Java type
    /// `javaType`.
    private HostForm formOf(
            Type type,
            java.lang.reflect.Type javaType,
            Direction direction,
            Type whole,
            java.lang.reflect.Type wholeJavaType) {
        var raw = rawClassOf(javaType);
        return switch (type) {
            case BuiltinType builtin -> builtinForm(builtin, raw, direction, whole, wholeJavaType);
            case NullableType(var base)
            when base == BuiltinType.STRING ->
                reference(type, String.class, true, raw, direction, whole, wholeJavaType);
            case JavaClassType classType ->
                reference(type, classType.declaredClass().javaClass(), false, raw, direction, whole, wholeJavaType);
            case NullableType(JavaClassType classType) ->
                reference(type, classType.declaredClass().javaClass(), true, raw, direction, whole, wholeJavaType);
            case StructType struct -> structForm(struct, raw, direction, whole, wholeJavaType);
            case SumType(var symbol) -> enumForm(type, symbol, raw, raw == Object.class, whole, wholeJavaType);
            case OptionType(var valueType) -> optionForm(type, valueType, javaType, direction, whole, wholeJavaType);
            case ListType(var elementType) ->
                sequenceForm(type, elementType, javaType, direction, whole, wholeJavaType);
            case ArrayType(var elementType) ->
                sequenceForm(type, elementType, javaType, direction, whole, wholeJavaType);
            case MapType map -> mapForm(map, javaType, direction, whole, wholeJavaType);
            default -> throw cannotCross(whole, wholeJavaType, "its type '" + type.displayName() + "' cannot cross");
        };
    }

    private static HostForm builtinForm(
            BuiltinType type, Class<?> raw, Direction direction, Type whole, java.lang.reflect.Type wholeJavaType) {
        return switch (type) {
            case I32 -> scalar(type, ScalarForm.Kind.I32, raw, int.class, Integer.class, whole, wholeJavaType);
            case I64 -> scalar(type, ScalarForm.Kind.I64, raw, long.class, Long.class, whole, wholeJavaType);
            case F32 -> scalar(type, ScalarForm.Kind.F32, raw, float.class, Float.class, whole, wholeJavaType);
            case BOOL -> scalar(type, ScalarForm.Kind.BOOL, raw, boolean.class, Boolean.class, whole, wholeJavaType);
            case STRING -> reference(type, String.class, false, raw, direction, whole, wholeJavaType);
            default -> throw cannotCross(whole, wholeJavaType, "its type '" + type.displayName() + "' cannot cross");
        };
    }

    private static ScalarForm scalar(
            Type type,
            ScalarForm.Kind kind,
            Class<?> raw,
            Class<?> primitive,
            Class<?> box,
            Type whole,
            java.lang.reflect.Type wholeJavaType) {
        if (raw != primitive && raw != box && raw != Object.class) {
            throw cannotCross(
                    whole,
                    wholeJavaType,
                    "'" + type.displayName() + "' crosses as " + primitive.getName() + ", " + box.getName()
                            + " or Object");
        }
        return new ScalarForm(type, kind, box, false);
    }

    private static ScalarForm reference(
            Type type,
            Class<?> referenceClass,
            boolean nullable,
            Class<?> raw,
            Direction direction,
            Type whole,
            java.lang.reflect.Type wholeJavaType) {
        var fits = direction == Direction.TO_HOST
                ? raw.isAssignableFrom(referenceClass)
                : raw == Object.class || referenceClass.isAssignableFrom(raw);
        if (!fits) {
            throw cannotCross(
                    whole,
                    wholeJavaType,
                    "'" + type.displayName() + "' crosses as " + referenceClass.getName() + " or Object");
        }
        return new ScalarForm(type, ScalarForm.Kind.REFERENCE, referenceClass, nullable);
    }

    private HostForm structForm(
            StructType struct, Class<?> raw, Direction direction, Type whole, java.lang.reflect.Type wholeJavaType) {
        var records = classes.structRecords().recordsOf(struct.symbol());
        if (records.isEmpty()) {
            throw cannotCross(
                    whole,
                    wholeJavaType,
                    "struct '" + struct.displayName()
                            + "' has no record: declare it with Engine.Builder.declareStruct, "
                            + "or map a record to it with mapRecord");
        }
        if (raw == Object.class || raw == Record.class) {
            var byRecord = new HashMap<Class<?>, RecordForm>();
            for (var structRecord : records) {
                byRecord.put(
                        structRecord.record(),
                        recordForm(struct, structRecord.record(), direction, whole, wholeJavaType));
            }
            var primary = Objects.requireNonNull(byRecord.get(records.getFirst().record()));
            return direction == Direction.TO_HOST ? primary : new AnyRecordForm(struct, primary, byRecord);
        }
        for (var structRecord : records) {
            if (structRecord.record() == raw) {
                return recordForm(struct, raw, direction, whole, wholeJavaType);
            }
        }
        var names = records.stream()
                .map(structRecord -> structRecord.record().getName())
                .toList();
        throw cannotCross(
                whole,
                wholeJavaType,
                "struct '" + struct.displayName() + "' crosses as one of its records " + String.join(", ", names)
                        + ", or Object");
    }

    private RecordForm recordForm(
            StructType struct, Class<?> record, Direction direction, Type whole, java.lang.reflect.Type wholeJavaType) {
        var fields = struct.symbol().fields();
        var recordComponents = record.getRecordComponents();
        var accessors = new ArrayList<HostForm.ComponentReader>();
        var names = new ArrayList<String>();
        var components = new ArrayList<HostForm>();
        var positions = new ArrayList<int[]>();
        var offset = 0;
        for (var index = 0; index < fields.size(); index++) {
            var field = fields.get(index);
            var component = recordComponents[index];
            var count = layouts.layoutOf(field.type()).scalarCount();
            var accessor = HostLookups.handleOf(
                    MethodHandleInfo.REF_invokeVirtual,
                    record,
                    component.getName(),
                    MethodType.methodType(component.getType()));
            accessors.add(MethodHandleProxies.asInterfaceInstance(HostForm.ComponentReader.class, accessor));
            names.add(component.getName());
            components.add(formOf(field.type(), component.getGenericType(), direction, whole, wholeJavaType));
            positions.add(HostForm.consecutive(offset, count));
            offset += count;
        }
        var constructor = HostLookups.handleOf(
                        MethodHandleInfo.REF_newInvokeSpecial,
                        record,
                        "<init>",
                        HostLookups.canonicalConstructorType(record))
                .asSpreader(Object[].class, recordComponents.length);
        return new RecordForm(
                struct,
                record,
                MethodHandleProxies.asInterfaceInstance(HostForm.RecordConstructor.class, constructor),
                accessors,
                names,
                components,
                positions);
    }

    private HostForm enumForm(
            Type type,
            SumTypeSymbol symbol,
            Class<?> raw,
            boolean anything,
            Type whole,
            java.lang.reflect.Type wholeJavaType) {
        var names = new ArrayList<String>();
        for (var variant : symbol.variants()) {
            if (!variant.fields().isEmpty()) {
                throw cannotCross(
                        whole,
                        wholeJavaType,
                        "enum '" + type.displayName() + "' has a variant with fields, '" + variant.name()
                                + "': only enums whose variants have no fields cross");
            }
            names.add(variant.name());
        }
        var mapped = mappedEnum(symbol);
        if (raw == String.class || raw == CharSequence.class || (anything && mapped.isEmpty())) {
            return new EnumForm(type, names, List.of());
        }
        if (mapped.isPresent() && (anything || raw == mapped.get())) {
            var constants = new ArrayList<Object>();
            for (var name : names) {
                constants.add(constantNamed(mapped.get(), name));
            }
            return new EnumForm(type, names, constants);
        }
        var mapping = mapped.map(enumClass -> "it is mapped to " + enumClass.getName())
                .orElse("it is mapped to no Java enum (Engine.Builder.mapEnum)");
        throw cannotCross(
                whole,
                wholeJavaType,
                "enum '" + type.displayName() + "' crosses as String, Object or the Java enum mapped to it, and "
                        + mapping);
    }

    /// Returns the Java enum mapped to the script enum `symbol` (`Engine.Builder.mapEnum`), if any.
    public Optional<Class<?>> mappedEnum(SumTypeSymbol symbol) {
        if (!(symbol.origin() instanceof TypeOrigin.ModuleOrigin(var moduleName))) {
            return Optional.empty();
        }
        return classes.enumMapping(moduleName + "." + symbol.name());
    }

    private static Object constantNamed(Class<?> enumClass, String name) {
        for (var constant : enumClass.getEnumConstants()) {
            if (((Enum<?>) constant).name().equals(name)) {
                return constant;
            }
        }
        // The compiler checks a mapped enum's variants against the Java enum's constants (E0298).
        throw new IllegalStateException(enumClass.getName() + " has no constant " + name);
    }

    private HostForm optionForm(
            Type type,
            Type valueType,
            java.lang.reflect.Type javaType,
            Direction direction,
            Type whole,
            java.lang.reflect.Type wholeJavaType) {
        var raw = rawClassOf(javaType);
        var payloadPositions = layouts.fieldSlots(type, 0, 0).stream()
                .mapToInt(Integer::intValue)
                .toArray();
        if (raw == Optional.class || raw == Object.class) {
            var payload = formOf(valueType, typeArgument(javaType, 0), direction, whole, wholeJavaType);
            return new OptionForm(type, OptionForm.Wrapping.OPTIONAL, payload, payloadPositions);
        }
        if (raw == OptionalInt.class && valueType == BuiltinType.I32) {
            var payload = formOf(valueType, int.class, direction, whole, wholeJavaType);
            return new OptionForm(type, OptionForm.Wrapping.OPTIONAL_INT, payload, payloadPositions);
        }
        if (raw == OptionalLong.class && valueType == BuiltinType.I64) {
            var payload = formOf(valueType, long.class, direction, whole, wholeJavaType);
            return new OptionForm(type, OptionForm.Wrapping.OPTIONAL_LONG, payload, payloadPositions);
        }
        if (raw.isPrimitive() || valueType instanceof OptionType || valueType instanceof NullableType) {
            throw cannotCross(
                    whole,
                    wholeJavaType,
                    "'" + type.displayName() + "' crosses as Optional, OptionalInt for Option<i32>, OptionalLong "
                            + "for Option<i64>, or a reference that is null for None when its value is never null");
        }
        var payload = formOf(valueType, javaType, direction, whole, wholeJavaType);
        return new OptionForm(type, OptionForm.Wrapping.NULLABLE, payload, payloadPositions);
    }

    private HostForm sequenceForm(
            Type type,
            Type elementType,
            java.lang.reflect.Type javaType,
            Direction direction,
            Type whole,
            java.lang.reflect.Type wholeJavaType) {
        var raw = rawClassOf(javaType);
        var columns = ColumnLayout.of(elementType, layouts);
        if (raw.isArray()) {
            var componentType = javaType instanceof GenericArrayType generic
                    ? generic.getGenericComponentType()
                    : raw.getComponentType();
            var element = formOf(elementType, componentType, direction, whole, wholeJavaType);
            return new SequenceForm(type, element, columns, raw.getComponentType());
        }
        var fits = direction == Direction.TO_HOST
                ? raw.isAssignableFrom(List.class)
                : raw == Object.class
                        || raw == List.class
                        || raw == Collection.class
                        || raw == Iterable.class
                        || raw == SequencedCollection.class;
        if (!fits) {
            throw cannotCross(
                    whole,
                    wholeJavaType,
                    "'" + type.displayName() + "' crosses as a Java array, java.util.List or Object");
        }
        var element = formOf(elementType, typeArgument(javaType, 0), direction, whole, wholeJavaType);
        return new SequenceForm(type, element, columns, null);
    }

    private HostForm mapForm(
            MapType map,
            java.lang.reflect.Type javaType,
            Direction direction,
            Type whole,
            java.lang.reflect.Type wholeJavaType) {
        if (direction == Direction.TO_SCRIPT) {
            throw cannotCross(whole, wholeJavaType, "a map crosses from a script to the host only");
        }
        var raw = rawClassOf(javaType);
        if (!raw.isAssignableFrom(SequencedMap.class)) {
            throw cannotCross(
                    whole,
                    wholeJavaType,
                    "'" + map.displayName() + "' crosses as java.util.Map, SequencedMap or Object");
        }
        var key = formOf(map.keyType(), typeArgument(javaType, 0), direction, whole, wholeJavaType);
        var value = formOf(map.valueType(), typeArgument(javaType, 1), direction, whole, wholeJavaType);
        return new MapForm(map, key, value, ColumnLayout.ofMap(map, layouts));
    }

    /// Returns the class a value of the Java type `javaType` is an instance of: a class, the raw class of a
    /// parameterized type, the array class of a generic array, the bound of a wildcard or a type variable.
    public static Class<?> rawClassOf(java.lang.reflect.Type javaType) {
        return switch (javaType) {
            case Class<?> type -> type;
            case ParameterizedType parameterized -> rawClassOf(parameterized.getRawType());
            case GenericArrayType array ->
                rawClassOf(array.getGenericComponentType()).arrayType();
            case WildcardType wildcard -> rawClassOf(wildcard.getUpperBounds()[0]);
            case TypeVariable<?> variable -> rawClassOf(variable.getBounds()[0]);
            default -> Object.class;
        };
    }

    /// Returns the type argument `index` of `javaType`, the bound of a wildcard, or `Object` for a raw type.
    private static java.lang.reflect.Type typeArgument(java.lang.reflect.Type javaType, int index) {
        if (javaType instanceof ParameterizedType parameterized) {
            var argument = parameterized.getActualTypeArguments()[index];
            return argument instanceof WildcardType wildcard ? wildcard.getUpperBounds()[0] : argument;
        }
        return Object.class;
    }

    private static IllegalArgumentException cannotCross(Type type, java.lang.reflect.Type javaType, String reason) {
        return new IllegalArgumentException("a value of type '" + type.displayName() + "' cannot cross as "
                + javaType.getTypeName() + ": " + reason);
    }

    /// Returns the forms of `types` as `javaTypes`, one per position, crossing in `direction`.
    ///
    /// @throws IllegalArgumentException if one cannot cross, naming its position as `what` gives it
    public List<HostForm> ofEach(
            List<Type> types, List<java.lang.reflect.Type> javaTypes, Direction direction, IntFunction<String> what) {
        var forms = new ArrayList<HostForm>();
        for (var index = 0; index < types.size(); index++) {
            try {
                forms.add(of(types.get(index), javaTypes.get(index), direction));
            } catch (IllegalArgumentException exception) {
                throw new IllegalArgumentException(what.apply(index) + ": " + exception.getMessage(), exception);
            }
        }
        return forms;
    }

    /// Returns the classes and records of the engine whose types these forms convert.
    public JavaClasses classes() {
        return classes;
    }

    /// Returns the layouts the forms read values through.
    public Layouts layouts() {
        return layouts;
    }
}
