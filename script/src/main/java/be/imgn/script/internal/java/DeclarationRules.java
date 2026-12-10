package be.imgn.script.internal.java;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/// The rules of milestone 3 design 2.1 and 2.4 that depend on one declaration alone, and the public declarations
/// of a class in a deterministic order (reflection's order is unspecified).
final class DeclarationRules {

    /// By name, parameter types, then result type: a class file may declare two methods that differ in their
    /// result only, which javac writes only as bridges, so that no order depends on reflection's.
    private static final Comparator<Executable> BY_NAME_AND_PARAMETERS = Comparator.comparing(Executable::getName)
            .thenComparing(DeclarationRules::parameterDescriptor)
            .thenComparing(DeclarationRules::resultDescriptor);

    private DeclarationRules() {}

    /// Returns the public methods `type` itself declares, neither synthetic nor bridges (rule 1), sorted by name,
    /// parameter types and result type.
    static List<Method> publicMethods(Class<?> type) {
        return Arrays.stream(type.getDeclaredMethods())
                .filter(DeclarationRules::isPublicAndWritten)
                .sorted(BY_NAME_AND_PARAMETERS)
                .toList();
    }

    /// Returns the public constructors `type` declares, not synthetic (rule 1), sorted by parameter types.
    static List<Constructor<?>> publicConstructors(Class<?> type) {
        return Arrays.stream(type.getDeclaredConstructors())
                .filter(DeclarationRules::isPublicAndWritten)
                .sorted(BY_NAME_AND_PARAMETERS)
                .<Constructor<?>>map(constructor -> constructor)
                .toList();
    }

    /// Returns the public fields `type` itself declares, not synthetic (rule 1), sorted by name.
    static List<Field> publicFields(Class<?> type) {
        return Arrays.stream(type.getDeclaredFields())
                .filter(DeclarationRules::isPublicAndWritten)
                .sorted(Comparator.comparing(Field::getName))
                .toList();
    }

    /// Returns whether `member` is static.
    static boolean isStatic(Member member) {
        return Modifier.isStatic(member.getModifiers());
    }

    /// Returns whether the erased signature of `executable` mentions a forbidden type (rule 3).
    static boolean mentionsForbiddenType(Executable executable) {
        return signatureTypes(executable).anyMatch(ForbiddenTypes::isForbidden);
    }

    /// Returns whether a parameter of `executable` has an undeclared type that script code cannot access, so that
    /// no script value can have it (design 2.4). A declared class or struct record of `valueTypes` is reachable
    /// whatever its package: the engine checked it when it was declared, or declared it for the runtime's warm-up.
    static boolean hasInaccessibleParameter(Executable executable, ValueTypes valueTypes) {
        return Arrays.stream(executable.getParameterTypes())
                .anyMatch(type -> !valueTypes.isDeclared(type) && !ValueTypes.isAccessible(type));
    }

    /// Returns the descriptor of the parameter types of `executable`, such as `(ILjava/lang/String;)`: the key by
    /// which overrides are merged into one member.
    static String parameterDescriptor(Executable executable) {
        var descriptor = new StringBuilder("(");
        for (var parameterType : executable.getParameterTypes()) {
            descriptor.append(parameterType.descriptorString());
        }
        return descriptor.append(')').toString();
    }

    /// Returns the field that Java finds as `name` in `type` (JVMS 5.4.3.2), whatever its access: one `type`
    /// declares, else one of its superinterfaces', else its superclass's; `null` if there is none.
    static @Nullable Field resolveField(Class<?> type, String name) {
        for (var field : type.getDeclaredFields()) {
            if (field.getName().equals(name)) {
                return field;
            }
        }
        for (var superinterface : type.getInterfaces()) {
            var field = resolveField(superinterface, name);
            if (field != null) {
                return field;
            }
        }
        var superclass = type.getSuperclass();
        return superclass == null ? null : resolveField(superclass, name);
    }

    private static String resultDescriptor(Executable executable) {
        return executable instanceof Method method
                ? method.getReturnType().descriptorString()
                : void.class.descriptorString();
    }

    private static Stream<Class<?>> signatureTypes(Executable executable) {
        var parameterTypes = Arrays.stream(executable.getParameterTypes());
        return executable instanceof Method method
                ? Stream.concat(parameterTypes, Stream.of(method.getReturnType()))
                : parameterTypes;
    }

    private static boolean isPublicAndWritten(Member member) {
        var isBridge = member instanceof Method method && method.isBridge();
        return Modifier.isPublic(member.getModifiers()) && !member.isSynthetic() && !isBridge;
    }
}
