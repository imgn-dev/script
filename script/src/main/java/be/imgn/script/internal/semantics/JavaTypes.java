package be.imgn.script.internal.semantics;

import be.imgn.script.internal.java.JavaMethod;
import be.imgn.script.internal.java.JavaValueType;
import java.util.Map;

/// The script types of the values that cross the boundary with Java (milestone 3 design 2.4, 4.4, 5.1): what a
/// script sees of a Java result or field, and what it may pass as a Java argument.
///
/// Java `int`, `float`, `boolean` and `String` are `i32`, `f32`, `bool` and `string`, `void` is unit, and the other
/// primitives are [JavaPrimitiveType]s. A reference type is nullable (`T?`) when its nullness says so. A record
/// declared or mapped as a struct is its struct, or an `Option` of it when nullable (milestone 4 design 8.2).
public final class JavaTypes {

    private static final Map<Class<?>, Type> PRIMITIVE_TYPES = Map.of(
            int.class, BuiltinType.I32,
            float.class, BuiltinType.F32,
            boolean.class, BuiltinType.BOOL,
            void.class, BuiltinType.UNIT,
            long.class, new JavaPrimitiveType(JavaPrimitiveKind.LONG),
            double.class, new JavaPrimitiveType(JavaPrimitiveKind.DOUBLE),
            short.class, new JavaPrimitiveType(JavaPrimitiveKind.SHORT),
            byte.class, new JavaPrimitiveType(JavaPrimitiveKind.BYTE),
            char.class, new JavaPrimitiveType(JavaPrimitiveKind.CHAR));

    private JavaTypes() {}

    /// Returns the type of a value coming from Java: a result or a field read. An undeclared class is seen as its
    /// declared supertype, or as an opaque type (design 2.4).
    public static Type resultType(JavaValueType valueType) {
        var type = switch (valueType) {
            case JavaValueType.Primitive(var javaClass) -> primitiveType(javaClass);
            case JavaValueType.JavaString _ -> BuiltinType.STRING;
            case JavaValueType.Declared declared -> new JavaClassType(declared.declaredClass());
            case JavaValueType.SeenAsDeclared seenAs -> new JavaClassType(seenAs.declaredSupertype());
            case JavaValueType.Opaque opaque -> new OpaqueType(opaque.opaqueClass());
            case JavaValueType.StructRecord structRecord -> structType(structRecord);
        };
        return valueType instanceof JavaValueType.StructRecord ? type : withNullness(type, valueType);
    }

    /// Returns the type of a value coming from Java as generated code holds it before lowering takes it apart: its
    /// [#resultType], except that a record declared or mapped as a struct is the record object itself, an
    /// opaque type of the record class, nullable when the value may be `null` (milestone 4 design 8.2). Lowering
    /// stores that object in a hidden local, then reads its components through their accessors.
    public static Type heldType(JavaValueType valueType) {
        if (valueType instanceof JavaValueType.StructRecord structRecord) {
            return recordObjectType(structRecord.javaClass(), structRecord.nullable());
        }
        return resultType(valueType);
    }

    /// Returns the type of a record object of `recordClass` held by generated code (milestone 4 design 8.2): an
    /// opaque type of its class, nullable if `nullable`.
    public static Type recordObjectType(Class<?> recordClass, boolean nullable) {
        var type = new OpaqueType(recordClass);
        return nullable ? new NullableType(type) : type;
    }

    /// Returns the type a value going to Java must be assignable to: an argument. An undeclared class accepts every
    /// value whose Java class is assignable to it (design 2.4), as its opaque type does. A record declared or
    /// mapped as a struct takes its struct, or an `Option` of it when nullable, which a plain struct also goes to
    /// as `Some` ([JavaValueChecks], milestone 4 design 8.2).
    public static Type parameterType(JavaValueType valueType) {
        var type = switch (valueType) {
            case JavaValueType.Primitive(var javaClass) -> primitiveType(javaClass);
            case JavaValueType.JavaString _ -> BuiltinType.STRING;
            case JavaValueType.Declared declared -> new JavaClassType(declared.declaredClass());
            case JavaValueType.SeenAsDeclared seenAs -> new OpaqueType(seenAs.javaClass());
            case JavaValueType.Opaque opaque -> new OpaqueType(opaque.javaClass());
            case JavaValueType.StructRecord structRecord -> structType(structRecord);
        };
        return valueType instanceof JavaValueType.StructRecord ? type : withNullness(type, valueType);
    }

    /// Returns the type of a call of `method`, a Java method or constructor: the type of its result (design 4.4), or
    /// `Result<T, E>` when it maps exceptions to results (design 6.2), `E` being the declared class of the mapped
    /// exceptions or `string`.
    public static Type callType(JavaMethod method) {
        var valueType = resultType(method.result());
        var mapping = method.exceptionMapping();
        return mapping == null ? valueType : new ResultType(valueType, resultType(mapping.errorType()));
    }

    /// Returns the type of a call of `method` as generated code holds it: its [#callType], with the [#heldType] of
    /// its result in place of the result's script type, so that the `Result` of a mapped call returning a record
    /// holds the record object (milestone 4 design 7.8).
    public static Type heldCallType(JavaMethod method) {
        var valueType = heldType(method.result());
        var mapping = method.exceptionMapping();
        return mapping == null ? valueType : new ResultType(valueType, resultType(mapping.errorType()));
    }

    /// Returns the struct a record declared or mapped as a struct stands for, or an `Option` of it when the value
    /// may be `null` (milestone 4 design 8.2).
    private static Type structType(JavaValueType.StructRecord structRecord) {
        var type = structRecord.record().struct().type();
        return structRecord.nullable() ? new OptionType(type) : type;
    }

    private static Type primitiveType(Class<?> javaClass) {
        var type = PRIMITIVE_TYPES.get(javaClass);
        if (type == null) {
            throw new IllegalArgumentException("not a primitive type: " + javaClass);
        }
        return type;
    }

    private static Type withNullness(Type type, JavaValueType valueType) {
        return valueType.nullable() ? new NullableType(type) : type;
    }
}
