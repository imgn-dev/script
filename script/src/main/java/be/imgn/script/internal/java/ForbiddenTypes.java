package be.imgn.script.internal.java;

import java.util.Set;

/// The Java types that lead to reflection, class loading or method handles (milestone 3 design 2.3): no member
/// whose erased signature mentions one is visible to scripts, and none of them can be declared.
///
/// They are [Class], [ClassLoader] and its subclasses, [Module], [ModuleLayer], [Package], [StackWalker], the
/// types nested in any of these, and every type of the packages `java.lang.reflect`, `java.lang.invoke`,
/// `java.lang.constant` and `java.lang.runtime`. An array is forbidden when its element type is.
public final class ForbiddenTypes {

    private static final Set<Class<?>> CLASSES =
            Set.of(Class.class, Module.class, ModuleLayer.class, Package.class, StackWalker.class);

    private static final Set<String> PACKAGES =
            Set.of("java.lang.reflect", "java.lang.invoke", "java.lang.constant", "java.lang.runtime");

    private ForbiddenTypes() {}

    /// Returns whether `type` is forbidden.
    public static boolean isForbidden(Class<?> type) {
        var elementType = elementTypeOf(type);
        if (PACKAGES.contains(elementType.getPackageName())) {
            return true;
        }
        // A nested type such as StackWalker.StackFrame or ModuleLayer.Controller is as dangerous as its enclosing
        // type, so the whole chain of enclosing classes is checked.
        for (Class<?> current = elementType; current != null; current = current.getEnclosingClass()) {
            if (CLASSES.contains(current) || ClassLoader.class.isAssignableFrom(current)) {
                return true;
            }
        }
        return false;
    }

    private static Class<?> elementTypeOf(Class<?> type) {
        var elementType = type;
        while (elementType.isArray()) {
            elementType = elementType.getComponentType();
        }
        return elementType;
    }
}
