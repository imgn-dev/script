package be.imgn.script.internal.java;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/// The supertypes of a Java class in the order in which the class model looks for the nearest declared one
/// (milestone 3 design 2.4): the superclass chain, nearest first, then the interfaces breadth first.
public final class Supertypes {

    private Supertypes() {}

    /// Returns every supertype of `type`, without `type` itself: [#superclassChain(Class)], then
    /// [#interfacesBreadthFirst(Class)].
    public static List<Class<?>> of(Class<?> type) {
        var supertypes = new ArrayList<Class<?>>(superclassChain(type));
        supertypes.addAll(interfacesBreadthFirst(type));
        return supertypes;
    }

    /// Returns the superclasses of `type`, nearest first, ending at [Object]; none for an interface or [Object].
    static List<Class<?>> superclassChain(Class<?> type) {
        var chain = new ArrayList<Class<?>>();
        for (Class<?> superclass = type.getSuperclass(); superclass != null; superclass = superclass.getSuperclass()) {
            chain.add(superclass);
        }
        return chain;
    }

    /// Returns the interfaces `type` implements or extends, directly or not, each once: first the interfaces
    /// `type` and its superclasses name, nearest class first and each in declaration order, then breadth first
    /// the interfaces those extend.
    static List<Class<?>> interfacesBreadthFirst(Class<?> type) {
        var queue = new ArrayDeque<Class<?>>();
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            queue.addAll(List.of(current.getInterfaces()));
        }
        var visited = new LinkedHashSet<Class<?>>();
        while (!queue.isEmpty()) {
            var next = queue.removeFirst();
            if (visited.add(next)) {
                queue.addAll(List.of(next.getInterfaces()));
            }
        }
        return List.copyOf(visited);
    }
}
