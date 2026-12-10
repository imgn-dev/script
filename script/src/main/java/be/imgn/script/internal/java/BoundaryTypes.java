package be.imgn.script.internal.java;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/// The boundary types of an engine (milestone 3 design 2.4, `docs/design/05-04-compiler-runtime-allowlist.md` 5.4):
/// the undeclared classes that the visible members mention and script code can access, which generated code may
/// name in descriptors and class entries but never as the owner of a member reference. For an array type, its
/// element type is the boundary type. [String] is a script type, not a boundary type.
final class BoundaryTypes {

    private BoundaryTypes() {}

    /// Returns the boundary types of the models `models`, whose value types `valueTypes` mapped, sorted by name.
    static List<Class<?>> of(Collection<ClassModel> models, ValueTypes valueTypes) {
        var boundaryTypes = new LinkedHashSet<Class<?>>();
        for (var model : models) {
            valueTypesOf(model).forEach(valueType -> addBoundaryTypes(valueType, valueTypes, boundaryTypes));
        }
        var sorted = new ArrayList<>(boundaryTypes);
        sorted.sort(Comparator.comparing(Class::getName));
        return List.copyOf(sorted);
    }

    private static Stream<JavaValueType> valueTypesOf(ClassModel model) {
        var executables = Stream.concat(
                model.constructors().stream(), model.methods().values().stream().flatMap(List::stream));
        var executableTypes =
                executables.flatMap(method -> Stream.concat(method.parameters().stream(), Stream.of(method.result())));
        var fieldTypes = model.fields().values().stream().map(JavaField::type);
        return Stream.concat(executableTypes, fieldTypes);
    }

    private static void addBoundaryTypes(JavaValueType valueType, ValueTypes valueTypes, Set<Class<?>> boundaryTypes) {
        switch (valueType) {
            case JavaValueType.SeenAsDeclared seenAs -> addIfBoundary(seenAs.javaClass(), valueTypes, boundaryTypes);
            case JavaValueType.Opaque opaque -> {
                addIfBoundary(opaque.javaClass(), valueTypes, boundaryTypes);
                addIfBoundary(opaque.opaqueClass(), valueTypes, boundaryTypes);
            }
            case JavaValueType.Primitive _,
                    JavaValueType.JavaString _,
                    JavaValueType.Declared _,
                    JavaValueType.StructRecord _ -> {
                // Script types, declared classes and struct records are not boundary types.
            }
        }
    }

    /// Adds the element type of `type`, if it is an accessible class that is not declared; an inaccessible one is seen
    /// as
    /// an accessible supertype, which is added instead.
    private static void addIfBoundary(Class<?> type, ValueTypes valueTypes, Set<Class<?>> boundaryTypes) {
        var elementType = ValueTypes.elementTypeOf(type);
        var isScriptType = elementType.isPrimitive() || elementType == String.class;
        if (!isScriptType && !valueTypes.isDeclared(elementType) && ValueTypes.isAccessible(elementType)) {
            boundaryTypes.add(elementType);
        }
    }
}
