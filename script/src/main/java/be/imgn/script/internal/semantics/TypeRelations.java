package be.imgn.script.internal.semantics;

import java.lang.reflect.Modifier;

/// Relations between the Java classes of script types that pattern matching relies on (milestone 4 design 7.7).
public final class TypeRelations {

    private TypeRelations() {}

    /// Returns whether no object can be an instance of both `first` and `second`: both are classes, not interfaces,
    /// and neither is a subclass of the other; or one is a final class (records and enums included) that does not
    /// implement the other, an interface. Two interfaces are never disjoint, nor an interface and a class that
    /// is not final, since a subclass may implement it.
    public static boolean provablyDisjoint(Class<?> first, Class<?> second) {
        if (first.isAssignableFrom(second) || second.isAssignableFrom(first)) {
            return false;
        }
        if (!first.isInterface() && !second.isInterface()) {
            return true;
        }
        return isFinal(first) || isFinal(second);
    }

    /// Returns whether `type` can have no subclass. An enum whose constants have bodies is not `final` in the class
    /// file, but it can have no subclass beyond those bodies, which are its own.
    private static boolean isFinal(Class<?> type) {
        return Modifier.isFinal(type.getModifiers()) || type.isEnum() || type.isRecord();
    }
}
