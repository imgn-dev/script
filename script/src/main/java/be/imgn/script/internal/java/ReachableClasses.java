package be.imgn.script.internal.java;

import be.imgn.script.internal.runtime.CompilerRuntime;
import java.util.Collection;
import java.util.Collections;
import java.util.SortedMap;
import java.util.TreeMap;

/// The classes script code of an engine can reach, by binary name (milestone 3 design 1.2): the compiler-runtime
/// list, the declared classes, the struct records (milestone 4 design 8.4) and the boundary types. A script class
/// loader resolves classes by name, so it can see only one class of each name.
final class ReachableClasses {

    private ReachableClasses() {}

    /// Returns the classes of the compiler-runtime list, by binary name.
    static SortedMap<String, Class<?>> runtimeOnly() {
        return Collections.unmodifiableSortedMap(new TreeMap<>(CompilerRuntime.loadableClasses()));
    }

    /// Returns the classes of the compiler-runtime list, `declaredClasses` (struct records included) and
    /// `boundaryTypes`, by binary name.
    ///
    /// @throws IllegalStateException if two of them are different classes of the same binary name
    static SortedMap<String, Class<?>> of(Collection<Class<?>> declaredClasses, Collection<Class<?>> boundaryTypes) {
        var classesByName = new TreeMap<>(CompilerRuntime.loadableClasses());
        for (var reachable : declaredClasses) {
            add(reachable, classesByName);
        }
        for (var reachable : boundaryTypes) {
            add(reachable, classesByName);
        }
        return Collections.unmodifiableSortedMap(classesByName);
    }

    private static void add(Class<?> reachable, SortedMap<String, Class<?>> classesByName) {
        var other = classesByName.putIfAbsent(reachable.getName(), reachable);
        if (other != null && other != reachable) {
            throw new IllegalStateException("cannot build the engine: scripts would reach two classes named "
                    + reachable.getName() + ", from " + describeLoader(other.getClassLoader()) + " and "
                    + describeLoader(reachable.getClassLoader())
                    + ", but a script class loader resolves classes by name, so it can see only one");
        }
    }

    private static String describeLoader(ClassLoader loader) {
        if (loader == null) {
            return "the bootstrap class loader";
        }
        var name = loader.getName();
        return name == null
                ? "a class loader of class " + loader.getClass().getName()
                : "the class loader '" + name + "'";
    }
}
