package be.imgn.script.internal.java;

import java.lang.reflect.Member;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// The exceptions mapped to results for visible methods and constructors (milestone 3 design 6.2), and the check
/// that every mapping a declaration makes applies to a visible one (plan amendment 7).
final class ExceptionMappings {

    private final Map<Class<?>, DeclaredClass> declaredClasses;

    /// Creates the mappings of the engine whose declared classes are `declaredClasses`, by Java class.
    ExceptionMappings(Map<Class<?>, DeclaredClass> declaredClasses) {
        this.declaredClasses = declaredClasses;
    }

    /// Returns the mapping of the member named `name` (`new` for constructors) whose declarations are
    /// `declarations`, seen through the class `through`, as the declarations `declaringOptions` map it (that of
    /// `through`, and those declaring it), or `null` if none maps an exception for it.
    @Nullable
    ExceptionMappingInfo of(
            Class<?> through,
            String name,
            List<? extends Member> declarations,
            Set<DeclarationOptions> declaringOptions) {
        var exceptionTypes = new LinkedHashSet<Class<? extends Exception>>();
        for (var options : declaringOptions) {
            exceptionTypes.addAll(options.mappingsByName().getOrDefault(name, Set.of()));
            options.mappingsByMember().forEach((member, mapped) -> {
                if (MemberSelection.namesAny(through, List.of(member), declarations)) {
                    exceptionTypes.addAll(mapped);
                }
            });
        }
        if (exceptionTypes.isEmpty()) {
            return null;
        }
        var mappedTypes = new ArrayList<>(exceptionTypes);
        return new ExceptionMappingInfo(mappedTypes, errorType(mappedTypes));
    }

    /// Checks that every mapping of `options` names a method or constructor visible in `model`, the model of its
    /// class. `visibleDeclarations` holds the declarations of each visible method and constructor.
    ///
    /// @throws IllegalStateException if one does not
    static void requireVisible(DeclarationOptions options, ClassModel model, List<List<Member>> visibleDeclarations) {
        for (var name : options.mappingsByName().keySet()) {
            var visible = name.equals(ClassMembers.CONSTRUCTORS)
                    ? !model.constructors().isEmpty()
                    : !model.methods(name).isEmpty();
            if (!visible) {
                throw notVisible(options, "'" + name + "'");
            }
        }
        var through = options.declaredClass().javaClass();
        for (var member : options.mappingsByMember().keySet()) {
            var visible = visibleDeclarations.stream()
                    .anyMatch(declarations -> MemberSelection.namesAny(through, List.of(member), declarations));
            if (!visible) {
                throw notVisible(options, member.toString());
            }
        }
    }

    /// Returns the first declared class on the superclass chain of the first of `mappedTypes` that is a supertype
    /// of all of them, else `string`.
    private JavaValueType errorType(List<Class<? extends Exception>> mappedTypes) {
        for (Class<?> candidate = mappedTypes.getFirst(); candidate != null; candidate = candidate.getSuperclass()) {
            var declaredClass = declaredClasses.get(candidate);
            if (declaredClass != null && isSupertypeOfAll(candidate, mappedTypes)) {
                return new JavaValueType.Declared(declaredClass, false);
            }
        }
        return new JavaValueType.JavaString(false);
    }

    private static boolean isSupertypeOfAll(Class<?> candidate, List<Class<? extends Exception>> mappedTypes) {
        return mappedTypes.stream().allMatch(candidate::isAssignableFrom);
    }

    private static IllegalStateException notVisible(DeclarationOptions options, String member) {
        return new IllegalStateException("cannot build the engine: the declaration of "
                + options.declaredClass().javaClass().getName() + " maps exceptions of " + member
                + ", but scripts cannot see it through that class: it is hidden, has a parameter of an unsafe"
                + " generic type, mentions a forbidden or inaccessible type, or is declared by a class that is not"
                + " declared");
    }
}
