package be.imgn.script.internal.java;

import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.AnnotatedType;
import java.lang.reflect.AnnotatedTypeVariable;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.List;

/// Whether the reference types of a visible member's signature may be `null` (milestone 3 design 5.1).
///
/// For a result or a field type: a declaration override (`nullable`, `nonNull`) wins, then a JSpecify type-use
/// annotation on the type, then the null-marked scope. Enum constants are always non-null, and an unannotated
/// use of a type variable is nullable even in null-marked code (its nullness is parametric: the caller may have
/// instantiated it nullable). For a parameter: the annotation, then the scope.
///
/// A member is in a null-marked scope when the nearest of its method or constructor, its class, the classes
/// enclosing it, its package and its module that carries `@NullMarked` or `@NullUnmarked` carries `@NullMarked`,
/// or when the declaration of its class says `nullMarked()`.
///
/// Annotations are recognised by their type's name, so that a JSpecify loaded by another class loader is
/// recognised too. Reflection sees an annotation only if its class can be loaded from the annotated class's
/// loader; without it, every type counts as unannotated.
final class Nullness {

    private static final String NULLABLE = "org.jspecify.annotations.Nullable";
    private static final String NON_NULL = "org.jspecify.annotations.NonNull";
    private static final String NULL_MARKED = "org.jspecify.annotations.NullMarked";
    private static final String NULL_UNMARKED = "org.jspecify.annotations.NullUnmarked";

    private Nullness() {}

    /// Returns whether the result of `method`, seen through the declared class `viewer` and declared by the
    /// declared class `declaring`, may be `null`.
    static boolean isResultNullable(Method method, DeclarationOptions viewer, DeclarationOptions declaring) {
        var stated = statedByOverride(method.getName(), viewer, declaring);
        if (stated == Stated.UNSTATED) {
            stated = statedByAnnotation(method.getAnnotatedReturnType());
        }
        if (stated != Stated.UNSTATED) {
            return stated == Stated.NULLABLE;
        }
        return isTypeVariable(method.getAnnotatedReturnType()) || !isNullMarked(method, declaring);
    }

    /// Returns whether the value of `field`, seen through the declared class `viewer` and declared by the
    /// declared class `declaring`, may be `null`.
    static boolean isFieldNullable(Field field, DeclarationOptions viewer, DeclarationOptions declaring) {
        if (field.isEnumConstant()) {
            return false;
        }
        var stated = statedByOverride(field.getName(), viewer, declaring);
        if (stated == Stated.UNSTATED) {
            stated = statedByAnnotation(field.getAnnotatedType());
        }
        if (stated != Stated.UNSTATED) {
            return stated == Stated.NULLABLE;
        }
        return isTypeVariable(field.getAnnotatedType()) || !isNullMarked(field, declaring);
    }

    /// Returns whether the parameter at `index` of `executable`, declared by the declared class `declaring`, may
    /// be `null`. An unannotated type variable is non-null in null-marked code: a script cannot know how the
    /// caller instantiated it, so it may not pass `null`.
    static boolean isParameterNullable(Executable executable, int index, DeclarationOptions declaring) {
        var stated = statedByParameterAnnotation(executable, index);
        return stated == Stated.UNSTATED ? !isNullMarked(executable, declaring) : stated == Stated.NULLABLE;
    }

    private static Stated statedByOverride(String name, DeclarationOptions viewer, DeclarationOptions declaring) {
        for (var options : List.of(viewer, declaring)) {
            if (options.nullableNames().contains(name)) {
                return Stated.NULLABLE;
            }
            if (options.nonNullNames().contains(name)) {
                return Stated.NON_NULL;
            }
        }
        return Stated.UNSTATED;
    }

    /// Returns what an annotation on the type of the parameter at `index` states. Reflection may leave out the
    /// implicit parameters, such as the outer instance of an inner class's constructor, which come first and are
    /// unannotated.
    private static Stated statedByParameterAnnotation(Executable executable, int index) {
        var annotatedTypes = executable.getAnnotatedParameterTypes();
        var annotatedIndex = index - (executable.getParameterCount() - annotatedTypes.length);
        return annotatedIndex < 0 ? Stated.UNSTATED : statedByAnnotation(annotatedTypes[annotatedIndex]);
    }

    private static Stated statedByAnnotation(AnnotatedType type) {
        for (var annotation : type.getAnnotations()) {
            var annotationName = annotation.annotationType().getName();
            if (annotationName.equals(NULLABLE)) {
                return Stated.NULLABLE;
            }
            if (annotationName.equals(NON_NULL)) {
                return Stated.NON_NULL;
            }
        }
        return Stated.UNSTATED;
    }

    private static boolean isTypeVariable(AnnotatedType type) {
        return type instanceof AnnotatedTypeVariable;
    }

    /// Returns whether the component `component` of a record declared or mapped as a struct may be `null`
    /// (milestone 4 design 8.1): the annotation on its type, then the null-marked scope of its accessor.
    static boolean isComponentNullable(RecordComponent component) {
        var stated = statedByAnnotation(component.getAnnotatedType());
        if (stated != Stated.UNSTATED) {
            return stated == Stated.NULLABLE;
        }
        return !isInNullMarkedScope(component.getAccessor());
    }

    private static boolean isNullMarked(Member member, DeclarationOptions declaring) {
        return declaring.nullMarked() || isInNullMarkedScope(member);
    }

    private static boolean isInNullMarkedScope(Member member) {
        for (var scope : scopesOf(member)) {
            var marking = markingOf(scope);
            if (marking != Marking.NONE) {
                return marking == Marking.MARKED;
            }
        }
        return false;
    }

    /// Returns the scopes of `member`, innermost first: its method or constructor, its class and the classes
    /// enclosing it, its package and its module.
    private static List<AnnotatedElement> scopesOf(Member member) {
        var scopes = new ArrayList<AnnotatedElement>();
        if (member instanceof Executable executable) {
            scopes.add(executable);
        }
        var declaringClass = member.getDeclaringClass();
        for (Class<?> type = declaringClass; type != null; type = type.getEnclosingClass()) {
            scopes.add(type);
        }
        var declaringPackage = declaringClass.getPackage();
        if (declaringPackage != null) {
            scopes.add(declaringPackage);
        }
        var module = declaringClass.getModule();
        if (module.isNamed()) {
            scopes.add(module);
        }
        return scopes;
    }

    private static Marking markingOf(AnnotatedElement scope) {
        for (var annotation : scope.getDeclaredAnnotations()) {
            var annotationName = annotation.annotationType().getName();
            if (annotationName.equals(NULL_MARKED)) {
                return Marking.MARKED;
            }
            if (annotationName.equals(NULL_UNMARKED)) {
                return Marking.UNMARKED;
            }
        }
        return Marking.NONE;
    }

    /// What an override or an annotation states about a type's nullness.
    private enum Stated {
        NULLABLE,
        NON_NULL,
        UNSTATED
    }

    /// What a scope's annotations say.
    private enum Marking {
        MARKED,
        UNMARKED,
        NONE
    }
}
