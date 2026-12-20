package be.imgn.script.internal.java;

import be.imgn.script.ScriptTrap;
import be.imgn.script.internal.vm.GlobalPaths;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// What the declaration of a Java class on an engine states (milestone 3 design 1.1): its script name and
/// the options of its `ClassDeclaration`. Immutable; its sets and maps keep the order in which the host
/// named their elements.
///
/// Members are named by their Java name, `new` naming the constructors; a name covers every overload, and
/// both a field and methods of that name. A [Member] names one field, method or constructor exactly.
///
/// @param declaredClass the class and its script name
/// @param exposedNames the names of the members the declaration narrows the class to
/// @param exposedMembers the members the declaration narrows the class to, besides those of `exposedNames`
/// @param hiddenNames the names of the members the declaration hides, which wins over exposing them
/// @param hiddenMembers the members the declaration hides
/// @param nullMarked whether the class's unannotated reference types are non-null (milestone 3 design 5.1)
/// @param nullableNames the names of the methods and fields whose result or type is nullable
/// @param nonNullNames the names of the methods and fields whose result or type is non-null
/// @param mappingsByName the exceptions mapped to results, by the name of the methods or `new`
/// @param mappingsByMember the exceptions mapped to results, by method or constructor
/// @param allowErasedParameters whether members with parameters of unsafe erased types are visible
///     (milestone 3 design 2.1)
/// @param exposedOnly whether the engine shows scripts only the members a declaration exposes, even when it
///     exposes none (`Engine.Builder.exposedMembersOnly`, design 5.15)
/// @param description the host's description of the class, `null` if it gave none; never part of compilation
/// @param memberDescriptions the host's description of each member, by name (`new` for the constructors)
/// @param exactDescriptions the host's description of each member it named as a [Member], which wins over the one
///     of its name
public record DeclarationOptions(
        DeclaredClass declaredClass,
        Set<String> exposedNames,
        Set<Member> exposedMembers,
        Set<String> hiddenNames,
        Set<Member> hiddenMembers,
        boolean nullMarked,
        Set<String> nullableNames,
        Set<String> nonNullNames,
        Map<String, Set<Class<? extends Exception>>> mappingsByName,
        Map<Member, Set<Class<? extends Exception>>> mappingsByMember,
        boolean allowErasedParameters,
        boolean exposedOnly,
        @Nullable String description,
        Map<String, String> memberDescriptions,
        Map<Member, String> exactDescriptions) {

    public DeclarationOptions {
        exposedNames = orderedCopy(exposedNames);
        exposedMembers = orderedCopy(exposedMembers);
        hiddenNames = orderedCopy(hiddenNames);
        hiddenMembers = orderedCopy(hiddenMembers);
        nullableNames = orderedCopy(nullableNames);
        nonNullNames = orderedCopy(nonNullNames);
        mappingsByName = orderedCopy(mappingsByName);
        mappingsByMember = orderedCopy(mappingsByMember);
        memberDescriptions = Collections.unmodifiableSequencedMap(new LinkedHashMap<>(memberDescriptions));
        exactDescriptions = Collections.unmodifiableSequencedMap(new LinkedHashMap<>(exactDescriptions));
    }

    /// Returns whether the declaration narrows the class to the members it exposes: when it exposes some, or the
    /// engine shows scripts only exposed members.
    public boolean narrowed() {
        return exposedOnly || !exposedNames.isEmpty() || !exposedMembers.isEmpty();
    }

    /// Returns these options on an engine that shows scripts only the members a declaration exposes.
    public DeclarationOptions withExposedOnly() {
        return new DeclarationOptions(
                declaredClass,
                exposedNames,
                exposedMembers,
                hiddenNames,
                hiddenMembers,
                nullMarked,
                nullableNames,
                nonNullNames,
                mappingsByName,
                mappingsByMember,
                allowErasedParameters,
                true,
                description,
                memberDescriptions,
                exactDescriptions);
    }

    private static <T> Set<T> orderedCopy(Set<T> elements) {
        return Collections.unmodifiableSequencedSet(new LinkedHashSet<>(elements));
    }

    private static <K> Map<K, Set<Class<? extends Exception>>> orderedCopy(
            Map<K, Set<Class<? extends Exception>>> mappings) {
        var copy = new LinkedHashMap<K, Set<Class<? extends Exception>>>();
        mappings.forEach((key, exceptionTypes) -> copy.put(key, orderedCopy(exceptionTypes)));
        return Collections.unmodifiableSequencedMap(copy);
    }

    /// Collects the options of the declaration of one class, checking each as it comes with what the class
    /// alone decides (milestone 3 design 1.2, 6.2, plan amendment 7): every name and [Member] must belong
    /// to the class, and every mapping must be one a script can use. Whether a member is visible is decided
    /// when the engine is built. Not thread-safe. Its callers have checked that no argument is `null`.
    public static final class Builder {

        private final Class<?> javaClass;
        private String scriptName;
        private final Set<String> exposedNames = new LinkedHashSet<>();
        private final Set<Member> exposedMembers = new LinkedHashSet<>();
        private final Set<String> hiddenNames = new LinkedHashSet<>();
        private final Set<Member> hiddenMembers = new LinkedHashSet<>();
        private boolean nullMarked;
        private final Set<String> nullableNames = new LinkedHashSet<>();
        private final Set<String> nonNullNames = new LinkedHashSet<>();
        private final Map<String, Set<Class<? extends Exception>>> mappingsByName = new LinkedHashMap<>();
        private final Map<Member, Set<Class<? extends Exception>>> mappingsByMember = new LinkedHashMap<>();
        private boolean allowErasedParameters;
        private @Nullable String description;
        private final Map<String, String> memberDescriptions = new LinkedHashMap<>();
        private final Map<Member, String> exactDescriptions = new LinkedHashMap<>();

        /// Starts the options of `javaClass`, which [DeclarableClasses] accepted, named by its simple name.
        public Builder(Class<?> javaClass) {
            this.javaClass = javaClass;
            this.scriptName = javaClass.getSimpleName();
        }

        /// Sets the script name.
        ///
        /// @throws IllegalArgumentException if it is not an identifier, or is a keyword or a predeclared
        ///     name
        public void name(String name) {
            validateScriptName(name);
            this.scriptName = name;
        }

        /// Narrows the class to the members named `names`, besides those exposed already.
        ///
        /// @throws IllegalArgumentException if `names` is empty, or the class has no public member of one
        ///     of them
        public void expose(String... names) {
            exposedNames.addAll(requireMemberNames(names, "expose"));
        }

        /// Narrows the class to `members`, besides those exposed already.
        ///
        /// @throws IllegalArgumentException if `members` is empty, or one of them is not a public member of
        ///     the class
        public void expose(Member... members) {
            exposedMembers.addAll(requireMembers(members, "expose"));
        }

        /// Hides the members named `names`.
        ///
        /// @throws IllegalArgumentException if `names` is empty, or the class has no public member of one
        ///     of them
        public void hide(String... names) {
            hiddenNames.addAll(requireMemberNames(names, "hide"));
        }

        /// Hides `members`.
        ///
        /// @throws IllegalArgumentException if `members` is empty, or one of them is not a public member of
        ///     the class
        public void hide(Member... members) {
            hiddenMembers.addAll(requireMembers(members, "hide"));
        }

        /// Makes the class's unannotated reference types non-null.
        public void nullMarked() {
            this.nullMarked = true;
        }

        /// Makes the results and types of the methods and fields named `names` nullable.
        ///
        /// @throws IllegalArgumentException if `names` is empty, the class has no public method or field of
        ///     one of them, or one is non-null already
        public void nullable(String... names) {
            nullableNames.addAll(requireNullnessNames(names, nonNullNames, "nullable"));
        }

        /// Makes the results and types of the methods and fields named `names` non-null.
        ///
        /// @throws IllegalArgumentException if `names` is empty, the class has no public method or field of
        ///     one of them, or one is nullable already
        public void nonNull(String... names) {
            nonNullNames.addAll(requireNullnessNames(names, nullableNames, "nonNull"));
        }

        /// Maps `exceptionType` to a result for every method named `methodName`, or every constructor for
        /// `new`.
        ///
        /// @throws IllegalArgumentException if the class has no public method or constructor of that name,
        ///     one of those methods returns a Java primitive that is not a script type, or `exceptionType`
        ///     cannot be mapped
        public void mapException(String methodName, Class<?> exceptionType) {
            if (!ClassMembers.hasPublicMethodOrConstructor(javaClass, methodName)) {
                throw new IllegalArgumentException(
                        javaClass.getName() + " has no public method or constructor named '" + methodName + "'");
            }
            var unmappable = ClassMembers.methodWithUnmappableResult(javaClass, methodName);
            if (unmappable.isPresent()) {
                throw unmappableResult(unmappable.get());
            }
            mappingsByName
                    .computeIfAbsent(methodName, _ -> new LinkedHashSet<>())
                    .add(mappableException(exceptionType));
        }

        /// Maps `exceptionType` to a result for the method or constructor `method` only.
        ///
        /// @throws IllegalArgumentException if `method` is not a public method or constructor of the class,
        ///     returns a Java primitive that is not a script type, or `exceptionType` cannot be mapped
        public void mapException(Member method, Class<?> exceptionType) {
            ClassMembers.requireMemberOf(javaClass, method);
            if (method instanceof Field) {
                throw new IllegalArgumentException(
                        "cannot map exceptions of " + method + ": only methods and constructors throw exceptions");
            }
            if (method instanceof Method javaMethod && ClassMembers.hasUnmappableResult(javaMethod)) {
                throw unmappableResult(javaMethod);
            }
            mappingsByMember.computeIfAbsent(method, _ -> new LinkedHashSet<>()).add(mappableException(exceptionType));
        }

        /// Makes the members whose parameters have unsafe erased types visible.
        public void allowErasedParameters() {
            this.allowErasedParameters = true;
        }

        /// Sets the description of the class, replacing an earlier one.
        public void description(String text) {
            this.description = text;
        }

        /// Sets the description of the members named `name`, replacing an earlier one.
        ///
        /// @throws IllegalArgumentException if the class has no public member of that name
        public void describe(String name, String text) {
            requireMemberNames(new String[] {name}, "describe");
            memberDescriptions.put(name, text);
        }

        /// Sets the description of `member`, replacing an earlier one.
        ///
        /// @throws IllegalArgumentException if `member` is not a public member of the class
        public void describe(Member member, String text) {
            ClassMembers.requireMemberOf(javaClass, member);
            exactDescriptions.put(member, text);
        }

        /// Returns the options collected.
        ///
        /// @throws IllegalArgumentException if the script name, the class's simple name unless
        ///     [#name(String)] set it, is not a valid name
        public DeclarationOptions build() {
            validateScriptName(scriptName);
            return new DeclarationOptions(
                    new DeclaredClass(javaClass, scriptName),
                    exposedNames,
                    exposedMembers,
                    hiddenNames,
                    hiddenMembers,
                    nullMarked,
                    nullableNames,
                    nonNullNames,
                    mappingsByName,
                    mappingsByMember,
                    allowErasedParameters,
                    false,
                    description,
                    memberDescriptions,
                    exactDescriptions);
        }

        private void validateScriptName(String name) {
            GlobalPaths.validateName(name, "script name for " + javaClass.getName());
        }

        private Set<String> requireMemberNames(String[] names, String option) {
            requireSomething(names.length, option);
            for (var name : names) {
                if (!ClassMembers.hasPublicMember(javaClass, name)) {
                    throw new IllegalArgumentException(
                            javaClass.getName() + " has no public member named '" + name + "'");
                }
            }
            return new LinkedHashSet<>(List.of(names));
        }

        private Set<Member> requireMembers(Member[] members, String option) {
            requireSomething(members.length, option);
            for (var member : members) {
                ClassMembers.requireMemberOf(javaClass, member);
            }
            return new LinkedHashSet<>(List.of(members));
        }

        private Set<String> requireNullnessNames(String[] names, Set<String> opposite, String option) {
            requireSomething(names.length, option);
            for (var name : names) {
                if (!ClassMembers.hasPublicMethodOrField(javaClass, name)) {
                    throw new IllegalArgumentException(
                            javaClass.getName() + " has no public method or field named '" + name + "'");
                }
                if (opposite.contains(name)) {
                    throw new IllegalArgumentException(
                            "'" + name + "' of " + javaClass.getName() + " cannot be both nullable and non-null");
                }
            }
            return new LinkedHashSet<>(List.of(names));
        }

        private void requireSomething(int count, String option) {
            if (count == 0) {
                throw new IllegalArgumentException("'" + option + "' of " + javaClass.getName() + " names no member");
            }
        }

        private static Class<? extends Exception> mappableException(Class<?> exceptionType) {
            if (!Exception.class.isAssignableFrom(exceptionType)) {
                throw new IllegalArgumentException(
                        "cannot map " + exceptionType.getName() + ": it is not a java.lang.Exception");
            }
            if (exceptionType.isAssignableFrom(ScriptTrap.class)) {
                throw new IllegalArgumentException("cannot map " + exceptionType.getName()
                        + ": a script trap must pass through Java calls unchanged, so neither ScriptTrap nor one of"
                        + " its supertypes can be mapped");
            }
            return exceptionType.asSubclass(Exception.class);
        }

        private static IllegalArgumentException unmappableResult(Method method) {
            return new IllegalArgumentException("cannot map exceptions of " + method + ": it returns a Java "
                    + method.getReturnType().getName()
                    + ", which is not a script type and can only be converted from the call itself; map a method"
                    + " returning int, long or float instead");
        }
    }
}
