package be.imgn.script.internal.java;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.SequencedMap;

/// The members of a declared class that scripts can use through its type (milestone 3 design 2.1), computed when
/// the engine is built. Immutable; every list and map is in a deterministic order: names sorted, overloads sorted
/// by descriptor.
///
/// A member inherited from a declared supertype is listed with that supertype as its declaring class; where
/// several declared classes declare a method (an override), the one listed is the declaration with the most
/// specific result type, the nearest one on a tie (design 7.1).
///
/// @param declaredClass the declared class
/// @param declaredSupertypes the other declared classes it is a subtype of: those on its superclass chain,
///     nearest first, then its declared interfaces, breadth first (design 2.2, 2.4)
/// @param constructors its visible constructors; none for an interface or an abstract class
/// @param methods its visible methods, static and instance, by name
/// @param fields its visible fields, static and instance, by name
public record ClassModel(
        DeclaredClass declaredClass,
        List<DeclaredClass> declaredSupertypes,
        List<JavaMethod> constructors,
        SequencedMap<String, List<JavaMethod>> methods,
        SequencedMap<String, JavaField> fields) {

    public ClassModel {
        declaredSupertypes = List.copyOf(declaredSupertypes);
        constructors = List.copyOf(constructors);
        var methodsCopy = new LinkedHashMap<String, List<JavaMethod>>();
        methods.forEach((name, overloads) -> methodsCopy.put(name, List.copyOf(overloads)));
        methods = Collections.unmodifiableSequencedMap(methodsCopy);
        fields = Collections.unmodifiableSequencedMap(new LinkedHashMap<>(fields));
    }

    /// Returns the visible methods named `name`, static and instance, sorted by descriptor.
    public List<JavaMethod> methods(String name) {
        return methods.getOrDefault(name, List.of());
    }

    /// Returns the visible static methods named `name`, sorted by descriptor.
    public List<JavaMethod> staticMethods(String name) {
        return methods(name).stream().filter(JavaMethod::isStatic).toList();
    }

    /// Returns the visible instance methods named `name`, sorted by descriptor.
    public List<JavaMethod> instanceMethods(String name) {
        return methods(name).stream().filter(method -> !method.isStatic()).toList();
    }

    /// Returns the visible field named `name`, static or instance, if there is one.
    public Optional<JavaField> field(String name) {
        return Optional.ofNullable(fields.get(name));
    }
}
