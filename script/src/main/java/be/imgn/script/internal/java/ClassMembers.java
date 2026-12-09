package be.imgn.script.internal.java;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Optional;
import java.util.Set;

/// What a declaration may name in a class before the member model exists (milestone 3 design 1.1, 6.2): its
/// public members by name, and the [Member]s that belong to it. Whether a member is visible to scripts is decided
/// when the engine is built; these checks only make sure that a typo cannot silently expose or keep a member.
final class ClassMembers {

    /// The name that stands for the constructors of a class.
    static final String CONSTRUCTORS = "new";

    /// The Java primitive results that are not script types and that a script can only convert through a result
    /// form, which needs the call itself (milestone 3 design 4.5).
    private static final Set<Class<?>> UNMAPPABLE_RESULTS =
            Set.of(long.class, double.class, short.class, byte.class, char.class);

    private ClassMembers() {}

    /// Returns whether `type` has a public method or field named `name`, or public constructors if `name` is
    /// [#CONSTRUCTORS].
    static boolean hasPublicMember(Class<?> type, String name) {
        return hasPublicMethodOrField(type, name) || hasPublicMethodOrConstructor(type, name);
    }

    /// Returns whether `type` has a public method or field named `name`, its own or inherited.
    static boolean hasPublicMethodOrField(Class<?> type, String name) {
        return hasPublicMethod(type, name)
                || Arrays.stream(type.getFields())
                        .anyMatch(field -> field.getName().equals(name));
    }

    /// Returns whether `type` has a public method named `name`, its own or inherited, or public constructors if
    /// `name` is [#CONSTRUCTORS].
    static boolean hasPublicMethodOrConstructor(Class<?> type, String name) {
        return name.equals(CONSTRUCTORS) ? type.getConstructors().length > 0 : hasPublicMethod(type, name);
    }

    /// Returns a public method of `type` named `name` whose result is a Java primitive that is not a script type
    /// (`long`, `double`, `short`, `byte`, `char`), if there is one.
    static Optional<Method> methodWithUnmappableResult(Class<?> type, String name) {
        return Arrays.stream(type.getMethods())
                .filter(method -> method.getName().equals(name) && hasUnmappableResult(method))
                .findFirst();
    }

    /// Returns whether the result of `method` is a Java primitive that is not a script type.
    static boolean hasUnmappableResult(Method method) {
        return UNMAPPABLE_RESULTS.contains(method.getReturnType());
    }

    /// Checks that `member` is a public field, method or constructor of `type`: a constructor of `type` itself,
    /// or a field or method declared by `type` or one of its supertypes.
    ///
    /// @throws IllegalArgumentException if it is not
    static void requireMemberOf(Class<?> type, Member member) {
        if (!(member instanceof Field || member instanceof Method || member instanceof Constructor)) {
            throw new IllegalArgumentException(member + " is not a field, method or constructor");
        }
        var declaringClass = member.getDeclaringClass();
        var belongs = member instanceof Constructor ? declaringClass == type : declaringClass.isAssignableFrom(type);
        if (!belongs) {
            throw new IllegalArgumentException(member + " is not a member of " + type.getName());
        }
        if (!Modifier.isPublic(member.getModifiers())) {
            throw new IllegalArgumentException(member + " is not public");
        }
    }

    private static boolean hasPublicMethod(Class<?> type, String name) {
        return Arrays.stream(type.getMethods())
                .anyMatch(method -> method.getName().equals(name));
    }
}
