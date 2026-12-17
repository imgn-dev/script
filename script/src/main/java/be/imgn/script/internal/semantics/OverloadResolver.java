package be.imgn.script.internal.semantics;

import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.java.JavaMethod;
import be.imgn.script.internal.java.JavaValueType;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// Chooses which of several Java methods or constructors of one name a call means (milestone 3 design 4.2), with
/// Java's rules (JLS 15.12.2) restricted to the conversions of the language.
///
/// A candidate is **applicable** when it has as many parameters as the call has arguments, and each argument is
/// assignable to its parameter's script type (design 3.2), `null` only to a nullable one, or widened to it by an
/// implicit numeric widening (design 4.5), or a struct to `Some` of it for a record that may be `null` (milestone 4
/// design 8.2), or a function value to a host functional interface of its type (milestone 6 design 5.1). Among the
/// applicable candidates, one is **more specific** than another
/// when each of its Java parameter types is a subtype of the other's: references by
/// [Class#isAssignableFrom(Class)], undeclared classes included, primitives by JLS 4.10.1
/// (`byte < short < int < long < float < double`, `char < int`). The call means the one applicable candidate that
/// no other is more specific than; if there are several, it is ambiguous.
///
/// The result depends only on the order of the candidates, never on hash order: an ambiguity names the first two
/// maximally specific candidates in that order.
final class OverloadResolver {

    /// The primitive types that JLS 4.10.1 orders by subtyping, each a subtype of those after it.
    private static final List<Class<?>> NUMERIC_SUBTYPE_ORDER =
            List.of(byte.class, short.class, int.class, long.class, float.class, double.class);

    /// The implicit widenings (design 4.5): each Java primitive type, with the types it widens to without loss.
    private static final Map<Class<?>, Set<Class<?>>> LOSSLESS_WIDENINGS = Map.of(
            byte.class, Set.of(short.class, int.class, long.class, float.class, double.class),
            short.class, Set.of(int.class, long.class, float.class, double.class),
            char.class, Set.of(int.class, long.class, float.class, double.class),
            int.class, Set.of(double.class),
            float.class, Set.of(double.class));

    private OverloadResolver() {}

    /// Returns which of `candidates` a call with arguments of `argumentTypes`, none erroneous, means, on an engine
    /// whose classes and records are `classes`.
    static Resolution resolve(List<JavaMethod> candidates, List<Type> argumentTypes, JavaClasses classes) {
        var applicable = candidates.stream()
                .filter(candidate -> isApplicable(candidate, argumentTypes, classes))
                .toList();
        if (applicable.isEmpty()) {
            return new Resolution.NoneApplicable();
        }
        var maximallySpecific = applicable.stream()
                .filter(candidate -> applicable.stream().noneMatch(other -> isStrictlyMoreSpecific(other, candidate)))
                .toList();
        if (maximallySpecific.size() == 1) {
            return new Resolution.Resolved(maximallySpecific.getFirst());
        }
        return new Resolution.Ambiguous(maximallySpecific.get(0), maximallySpecific.get(1));
    }

    /// Returns whether an argument of type `argumentType` can be passed to a parameter of the script type
    /// `parameterType` by an implicit numeric widening (design 4.5): one of Java's widening primitive conversions
    /// (JLS 5.1.2) except `int → float`, `long → float` and `long → double`, which can lose information, and `int →
    /// long`, which would mix `i32` and `i64`. So `i32` widens to a Java `double`, `f32` to a `double`, and a Java
    /// `short` to `i32` or `i64`.
    static boolean isWidenedTo(Type argumentType, Type parameterType) {
        var argumentClass = primitiveClassOf(argumentType);
        var parameterClass = primitiveClassOf(parameterType);
        if (argumentClass == null || parameterClass == null) {
            return false;
        }
        return LOSSLESS_WIDENINGS.getOrDefault(argumentClass, Set.of()).contains(parameterClass);
    }

    /// Returns the Java primitive class of the values of `type`, or `null` if they are not primitives that widen.
    private static @Nullable Class<?> primitiveClassOf(Type type) {
        return switch (type) {
            case BuiltinType.I32 -> int.class;
            case BuiltinType.I64 -> long.class;
            case BuiltinType.F32 -> float.class;
            case JavaPrimitiveType(var kind) -> kind.javaClass();
            default -> null;
        };
    }

    private static boolean isApplicable(JavaMethod candidate, List<Type> argumentTypes, JavaClasses classes) {
        var parameters = candidate.parameters();
        if (parameters.size() != argumentTypes.size()) {
            return false;
        }
        for (var index = 0; index < parameters.size(); index++) {
            var argumentType = argumentTypes.get(index);
            var parameterType = JavaTypes.parameterType(parameters.get(index));
            var accepted = Assignability.isAssignable(argumentType, parameterType)
                    || isWidenedTo(argumentType, parameterType)
                    || JavaValueChecks.isWrappedInSome(argumentType, parameterType)
                    || CallbackInterfaces.converts(argumentType, parameterType, classes);
            if (!accepted) {
                return false;
            }
        }
        return true;
    }

    /// Returns whether `first` is more specific than `second` and not the other way round. Two candidates are
    /// more specific than each other only when they differ by records of the same structs, and neither is
    /// then strictly more specific than the other.
    private static boolean isStrictlyMoreSpecific(JavaMethod first, JavaMethod second) {
        return isMoreSpecific(first, second) && !isMoreSpecific(second, first);
    }

    /// Returns whether each Java parameter type of `first` is a subtype of that of `second`; both have the same
    /// number of parameters.
    static boolean isMoreSpecific(JavaMethod first, JavaMethod second) {
        var firstParameters = first.parameters();
        var secondParameters = second.parameters();
        for (var index = 0; index < firstParameters.size(); index++) {
            if (!isSubtype(firstParameters.get(index), secondParameters.get(index))) {
                return false;
            }
        }
        return true;
    }

    /// Returns whether the Java type of `subtype` is a subtype of that of `supertype` (JLS 4.10). A record declared
    /// or mapped as a struct is compared as its struct (milestone 4 design 8.2): two records of one struct are
    /// subtypes of each other, so that overloads that differ only by them are ambiguous, and no other type is.
    private static boolean isSubtype(JavaValueType subtype, JavaValueType supertype) {
        if (subtype instanceof JavaValueType.StructRecord || supertype instanceof JavaValueType.StructRecord) {
            return isSameStruct(subtype, supertype);
        }
        var subtypeClass = subtype.javaClass();
        var supertypeClass = supertype.javaClass();
        if (subtypeClass.isPrimitive() != supertypeClass.isPrimitive()) {
            return false;
        }
        if (subtypeClass.isPrimitive()) {
            return isPrimitiveSubtype(subtypeClass, supertypeClass);
        }
        return supertypeClass.isAssignableFrom(subtypeClass);
    }

    /// Returns whether `first` and `second` are both records of the same struct.
    private static boolean isSameStruct(JavaValueType first, JavaValueType second) {
        return first instanceof JavaValueType.StructRecord(var firstRecord, var _)
                && second instanceof JavaValueType.StructRecord(var secondRecord, var _)
                && firstRecord.struct().equals(secondRecord.struct());
    }

    /// Returns whether the primitive type `subtype` is a subtype of the primitive type `supertype` by JLS 4.10.1:
    /// the same type, or earlier in the numeric order, where `char` is a subtype of `int` and of what `int` is a
    /// subtype of.
    private static boolean isPrimitiveSubtype(Class<?> subtype, Class<?> supertype) {
        if (subtype == supertype) {
            return true;
        }
        var orderedSubtype = subtype == char.class ? int.class : subtype;
        var subtypePosition = NUMERIC_SUBTYPE_ORDER.indexOf(orderedSubtype);
        var supertypePosition = NUMERIC_SUBTYPE_ORDER.indexOf(supertype);
        return subtypePosition >= 0 && supertypePosition >= 0 && subtypePosition <= supertypePosition;
    }

    /// What a call of several candidates means.
    sealed interface Resolution {

        /// The call means `method`.
        ///
        /// @param method the most specific applicable candidate
        record Resolved(JavaMethod method) implements Resolution {}

        /// No candidate accepts the arguments.
        record NoneApplicable() implements Resolution {}

        /// Several applicable candidates are maximally specific: the first two of them, in the candidates' order.
        ///
        /// @param first the first maximally specific candidate
        /// @param second the second one
        record Ambiguous(JavaMethod first, JavaMethod second) implements Resolution {}
    }
}
