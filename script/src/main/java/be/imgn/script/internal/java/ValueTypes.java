package be.imgn.script.internal.java;

import java.lang.reflect.Modifier;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// Maps the erased Java types of member signatures to [JavaValueType]s (milestone 3 design 2.4): primitives,
/// `string`, records declared or mapped as structs (milestone 4 design 8.2), declared classes, and undeclared types
/// seen as their nearest declared supertype or as opaque.
final class ValueTypes {

    private final Map<Class<?>, DeclaredClass> declaredClasses;
    private final Map<Class<?>, StructRecord> structRecords;

    /// Creates the mapping for the engine whose declared classes are `declaredClasses` and whose struct records are
    /// `structRecords`, by Java class.
    ValueTypes(Map<Class<?>, DeclaredClass> declaredClasses, Map<Class<?>, StructRecord> structRecords) {
        this.declaredClasses = declaredClasses;
        this.structRecords = structRecords;
    }

    /// Returns the value type of the erased Java type `type`, nullable if `nullable` and `type` is not primitive.
    JavaValueType of(Class<?> type, boolean nullable) {
        if (type.isPrimitive()) {
            return new JavaValueType.Primitive(type);
        }
        if (type == String.class) {
            return new JavaValueType.JavaString(nullable);
        }
        return classType(type, nullable);
    }

    private JavaValueType classType(Class<?> type, boolean nullable) {
        // A struct record is never a declared class, nor seen as a sealed type that permits it.
        var structRecord = structRecords.get(type);
        if (structRecord != null) {
            return new JavaValueType.StructRecord(structRecord, nullable);
        }
        var declaredClass = declaredClasses.get(type);
        if (declaredClass != null) {
            return new JavaValueType.Declared(declaredClass, nullable);
        }
        return undeclared(type, nullable);
    }

    private JavaValueType undeclared(Class<?> type, boolean nullable) {
        if (type.isArray()) {
            // Arrays are never script types (`docs/language/10-java-integration.md` 10), whatever their element
            // type.
            var opaqueClass = isAccessible(type) ? type : Object.class;
            return new JavaValueType.Opaque(type, opaqueClass, nullable);
        }
        var declaredSupertype = nearestDeclaredSupertype(type);
        if (declaredSupertype != null) {
            return new JavaValueType.SeenAsDeclared(type, declaredSupertype, nullable);
        }
        return new JavaValueType.Opaque(type, nearestAccessibleClass(type), nullable);
    }

    /// Returns whether `type` is a declared class or a struct record, which script code can reach without being a
    /// boundary type.
    boolean isDeclared(Class<?> type) {
        return declaredClasses.containsKey(type) || structRecords.containsKey(type);
    }

    /// Returns whether code in a script class loader can name `type` in a class entry without an
    /// [IllegalAccessError] (JVMS 5.4.4): a primitive type, or a public class whose package is exported to script
    /// class loaders; an array type when its element type is.
    static boolean isAccessible(Class<?> type) {
        var elementType = elementTypeOf(type);
        if (elementType.isPrimitive()) {
            return true;
        }
        return Modifier.isPublic(elementType.getModifiers())
                && !elementType.isHidden()
                && ProbeModule.isExportedToScripts(elementType);
    }

    /// Returns the element type of `type` if it is an array type, else `type`.
    static Class<?> elementTypeOf(Class<?> type) {
        var elementType = type;
        while (elementType.isArray()) {
            elementType = elementType.getComponentType();
        }
        return elementType;
    }

    private @Nullable DeclaredClass nearestDeclaredSupertype(Class<?> type) {
        for (var supertype : Supertypes.of(type)) {
            var declaredClass = declaredClasses.get(supertype);
            if (declaredClass != null) {
                return declaredClass;
            }
        }
        return null;
    }

    /// Returns `type` if it is accessible, else the nearest accessible class on its superclass chain, which ends
    /// at the accessible [Object].
    private static Class<?> nearestAccessibleClass(Class<?> type) {
        if (isAccessible(type)) {
            return type;
        }
        for (var superclass : Supertypes.superclassChain(type)) {
            if (isAccessible(superclass)) {
                return superclass;
            }
        }
        return Object.class;
    }
}
