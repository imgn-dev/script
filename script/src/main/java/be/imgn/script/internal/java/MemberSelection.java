package be.imgn.script.internal.java;

import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// What a declaration's `hide` and `expose` select (milestone 3 design 2.1 rule 4): a member is selected unless
/// the declaration hides it, by name or as a [Member], and, if the declaration exposes members, only if it exposes
/// this one.
///
/// A member may have several declarations, a method and the declarations it overrides: naming any of them as a
/// [Member] names the member. A member is always seen through a declared class, whose type arguments decide
/// which methods override those of its generic supertypes.
public final class MemberSelection {

    private MemberSelection() {}

    /// Returns whether `options` select the member named `name` (`new` for constructors) whose declarations are
    /// `declarations`, seen through the class `through`.
    static boolean selects(
            DeclarationOptions options, Class<?> through, String name, List<? extends Member> declarations) {
        if (options.hiddenNames().contains(name) || namesAny(through, options.hiddenMembers(), declarations)) {
            return false;
        }
        return !options.narrowed()
                || options.exposedNames().contains(name)
                || namesAny(through, options.exposedMembers(), declarations);
    }

    /// Returns whether one of `namedMembers` names one of `declarations`, seen through the class `through`.
    static boolean namesAny(Class<?> through, Collection<Member> namedMembers, List<? extends Member> declarations) {
        for (var named : namedMembers) {
            for (var declaration : declarations) {
                if (names(through, named, declaration)) {
                    return true;
                }
            }
        }
        return false;
    }

    /// Returns the description that `descriptions`, by the [Member] a host named, give the member whose declaration
    /// is `declaration`, seen through the class `through`: that of the last named member that names it, or `null`
    /// if none does.
    public static @Nullable String descriptionOf(
            Map<Member, String> descriptions, Class<?> through, Member declaration) {
        @Nullable String found = null;
        for (var described : descriptions.entrySet()) {
            if (names(through, described.getKey(), declaration)) {
                found = described.getValue();
            }
        }
        return found;
    }

    /// Returns whether the member a host named, `named`, is `declaration` seen through `through`: the same field
    /// or constructor, or a method of the same name and parameter types, which an instance method overrides or is
    /// overridden by. The parameter types of a method of a generic supertype are those `through` gives it: naming
    /// `Handler.handle(Object)` names `handle(Hero)` through a class implementing `Handler<Hero>`. A bridge javac
    /// added names the methods it calls.
    private static boolean names(Class<?> through, Member named, Member declaration) {
        if (named instanceof Method bridge && bridge.isBridge()) {
            return GenericOverrides.targetsOf(bridge).stream().anyMatch(target -> names(through, target, declaration));
        }
        if (named instanceof Method namedMethod && declaration instanceof Method method) {
            var sameSignature = namedMethod.getName().equals(method.getName())
                    && Arrays.equals(namedMethod.getParameterTypes(), method.getParameterTypes());
            var overridable = !Modifier.isStatic(method.getModifiers())
                    || namedMethod.getDeclaringClass() == method.getDeclaringClass();
            var genericOverride = GenericOverrides.overrides(through, method, namedMethod)
                    || GenericOverrides.overrides(through, namedMethod, method);
            return (sameSignature && overridable) || genericOverride;
        }
        return named.equals(declaration);
    }
}
