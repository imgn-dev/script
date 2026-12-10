package be.imgn.script.internal.java;

import java.lang.constant.ConstantDescs;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SequencedMap;
import java.util.Set;
import java.util.TreeMap;

/// Computes the [ClassModel] of one declared class from reflection (milestone 3 design 2.1): its visible
/// constructors, methods and fields. Not thread-safe; used once.
///
/// A declaration (a method, constructor or field that a class itself declares) is a candidate when it is public
/// and written by hand (rule 1), its erased signature mentions no forbidden type (rule 3), no parameter type is
/// inaccessible (design 2.4), the declaration of its class selects it (rule 4) and no parameter has an unsafe
/// generic type unless both its class's declaration and this one allow it (rule 5). The members of this class
/// are the candidates of this class and of its declared supertypes (rule 2), except their static members and
/// constructors, that this class's declaration selects too; the declarations of one method along the hierarchy
/// (same name and erased parameter types) are one member. A member whose signature mentions a record declared or
/// mapped as a struct is left out: no record crosses the Java boundary yet (milestone 4 design 8.2).
final class ClassModelBuilder {

    private final DeclarationOptions options;
    private final Class<?> javaClass;
    private final List<DeclarationOptions> declaredSupertypes;
    private final ValueTypes valueTypes;
    private final ExceptionMappings exceptionMappings;
    private final List<List<Member>> visibleExecutableDeclarations = new ArrayList<>();
    private final Set<Member> exposedMembersFound = new HashSet<>();

    /// Prepares the model of the class `options` declares, on an engine whose declarations are `declarations`, by
    /// Java class.
    ClassModelBuilder(
            DeclarationOptions options,
            Map<Class<?>, DeclarationOptions> declarations,
            ValueTypes valueTypes,
            ExceptionMappings exceptionMappings) {
        this.options = options;
        this.javaClass = options.declaredClass().javaClass();
        this.declaredSupertypes = Supertypes.of(javaClass).stream()
                .map(declarations::get)
                .filter(Objects::nonNull)
                .toList();
        this.valueTypes = valueTypes;
        this.exceptionMappings = exceptionMappings;
    }

    /// Computes the model.
    ClassModel build() {
        var supertypes = declaredSupertypes.stream()
                .map(DeclarationOptions::declaredClass)
                .toList();
        return new ClassModel(options.declaredClass(), supertypes, constructors(), methods(), fields());
    }

    /// Returns the declarations of each visible constructor and method, once [#build()] has run: those of a
    /// method include the declarations it overrides.
    List<List<Member>> visibleExecutableDeclarations() {
        return List.copyOf(visibleExecutableDeclarations);
    }

    private List<JavaMethod> constructors() {
        if (javaClass.isInterface() || Modifier.isAbstract(javaClass.getModifiers())) {
            return List.of();
        }
        var constructors = new ArrayList<JavaMethod>();
        for (var constructor : DeclarationRules.publicConstructors(javaClass)) {
            var parameters = parameters(constructor, options);
            if (isCandidate(constructor, ClassMembers.CONSTRUCTORS, options) && !mentionsStructRecord(parameters)) {
                var declarations = List.<Member>of(constructor);
                var result = new JavaValueType.Declared(options.declaredClass(), false);
                var mapping = exceptionMappings.of(javaClass, ClassMembers.CONSTRUCTORS, declarations, Set.of(options));
                constructors.add(new JavaMethod(
                        options.declaredClass(),
                        ConstantDescs.INIT_NAME,
                        JavaMethod.Kind.CONSTRUCTOR,
                        parameters,
                        result,
                        mapping));
                visibleExecutableDeclarations.add(declarations);
            }
        }
        return constructors;
    }

    private SequencedMap<String, List<JavaMethod>> methods() {
        var methodsByName = new TreeMap<String, List<JavaMethod>>();
        for (var overrides : overrideGroups().values()) {
            var name = overrides.getFirst().method().getName();
            var declarations =
                    overrides.stream().<Member>map(MethodDeclaration::method).toList();
            if (!selects(options, name, declarations)) {
                continue;
            }
            var method = javaMethod(overrides, declarations);
            if (!mentionsStructRecord(method)) {
                methodsByName.computeIfAbsent(name, _ -> new ArrayList<>()).add(method);
                visibleExecutableDeclarations.add(declarations);
            }
        }
        return methodsByName;
    }

    /// Returns the candidate method declarations of this class and its declared supertypes, nearest first, grouped
    /// by name and erased parameter types, the groups sorted by those.
    private SequencedMap<String, List<MethodDeclaration>> overrideGroups() {
        var groups = new TreeMap<String, List<MethodDeclaration>>();
        for (var declaring : declaringOrder()) {
            var inherited = !declaring.declaredClass().equals(options.declaredClass());
            for (var method :
                    DeclarationRules.publicMethods(declaring.declaredClass().javaClass())) {
                var inheritedStatic = inherited && DeclarationRules.isStatic(method);
                if (!inheritedStatic && isCandidate(method, method.getName(), declaring)) {
                    var key = method.getName() + DeclarationRules.parameterDescriptor(method);
                    groups.computeIfAbsent(key, _ -> new ArrayList<>()).add(new MethodDeclaration(method, declaring));
                }
            }
        }
        return groups;
    }

    private JavaMethod javaMethod(List<MethodDeclaration> overrides, List<Member> declarations) {
        var chosen = mostSpecific(overrides);
        var method = chosen.method();
        var declaring = chosen.declaring();
        var kind = DeclarationRules.isStatic(method) ? JavaMethod.Kind.STATIC_METHOD : JavaMethod.Kind.INSTANCE_METHOD;
        var result = valueTypes.of(method.getReturnType(), Nullness.isResultNullable(method, options, declaring));
        var mappingOptions = new LinkedHashSet<DeclarationOptions>();
        mappingOptions.add(options);
        overrides.forEach(override -> mappingOptions.add(override.declaring()));
        var mapping = exceptionMappings.of(javaClass, method.getName(), declarations, mappingOptions);
        return new JavaMethod(
                declaring.declaredClass(), method.getName(), kind, parameters(method, declaring), result, mapping);
    }

    /// Returns the declaration whose result type is assignable to every other's, the nearest one if several are,
    /// else the nearest one.
    private static MethodDeclaration mostSpecific(List<MethodDeclaration> overrides) {
        for (var candidate : overrides) {
            var resultType = candidate.method().getReturnType();
            var isMostSpecific = overrides.stream()
                    .allMatch(other -> other.method().getReturnType().isAssignableFrom(resultType));
            if (isMostSpecific) {
                return candidate;
            }
        }
        return overrides.getFirst();
    }

    private SequencedMap<String, JavaField> fields() {
        var fieldsByName = new TreeMap<String, JavaField>();
        for (var declaring : declaringOrder()) {
            var inherited = !declaring.declaredClass().equals(options.declaredClass());
            for (var field :
                    DeclarationRules.publicFields(declaring.declaredClass().javaClass())) {
                // As in Java, the field of a name is the nearest one, of any access: a field this class declares
                // shadows an inherited one even if scripts cannot see it.
                var shadowed = !field.equals(DeclarationRules.resolveField(javaClass, field.getName()));
                var inheritedStatic = inherited && DeclarationRules.isStatic(field);
                if (!shadowed && !inheritedStatic && isFieldCandidate(field, declaring)) {
                    var javaField = javaField(field, declaring);
                    if (!(javaField.type() instanceof JavaValueType.StructRecord)) {
                        fieldsByName.put(field.getName(), javaField);
                    }
                }
            }
        }
        return fieldsByName;
    }

    private boolean isFieldCandidate(Field field, DeclarationOptions declaring) {
        var declarations = List.of(field);
        return !ForbiddenTypes.isForbidden(field.getType())
                && selects(declaring, field.getName(), declarations)
                && selects(options, field.getName(), declarations);
    }

    private JavaField javaField(Field field, DeclarationOptions declaring) {
        var type = valueTypes.of(field.getType(), Nullness.isFieldNullable(field, options, declaring));
        return new JavaField(
                declaring.declaredClass(),
                field.getName(),
                DeclarationRules.isStatic(field),
                type,
                writabilityOf(field, declaring));
    }

    private JavaField.Writability writabilityOf(Field field, DeclarationOptions declaring) {
        if (Modifier.isFinal(field.getModifiers())) {
            return JavaField.Writability.FINAL;
        }
        var safeType = allowsErasedParameters(declaring) || !UnsafeGenerics.isUnsafe(field.getGenericType());
        // A field of an inaccessible type is read with the result mapping, but no script value can be written to
        // it: a value of a declared subclass would make the verifier load the inaccessible type.
        return safeType && ValueTypes.isAccessible(field.getType())
                ? JavaField.Writability.WRITABLE
                : JavaField.Writability.READ_ONLY;
    }

    private boolean isCandidate(Executable executable, String name, DeclarationOptions declaring) {
        return !DeclarationRules.mentionsForbiddenType(executable)
                && !DeclarationRules.hasInaccessibleParameter(executable)
                && (allowsErasedParameters(declaring) || !UnsafeGenerics.hasUnsafeParameter(executable))
                && selects(declaring, name, List.of(executable));
    }

    /// Returns whether `declaring` selects the member named `name` whose declarations are `declarations`, noting
    /// the [Member]s that this class's declaration exposes among them.
    private boolean selects(DeclarationOptions declaring, String name, List<? extends Member> declarations) {
        if (declaring.declaredClass().equals(options.declaredClass())) {
            for (var exposed : options.exposedMembers()) {
                if (MemberSelection.namesAny(javaClass, List.of(exposed), declarations)) {
                    exposedMembersFound.add(exposed);
                }
            }
        }
        return MemberSelection.selects(declaring, javaClass, name, declarations);
    }

    /// Checks that every [Member] this class's declaration exposes names a member scripts can see through this
    /// class, once [#build()] has run: otherwise the host would believe it exposed. A hidden member needs no such
    /// check, since hiding a member scripts cannot see anyway does no harm.
    ///
    /// @throws IllegalStateException if one does not
    void requireExposedMembersFound() {
        for (var exposed : options.exposedMembers()) {
            if (!exposedMembersFound.contains(exposed)) {
                throw new IllegalStateException("cannot build the engine: the declaration of " + javaClass.getName()
                        + " exposes " + exposed + ", which is not a member scripts could see through that class");
            }
        }
    }

    /// Returns whether members declared by the class of `declaring` and seen through this class may have
    /// parameters of unsafe generic types: when both declarations allow them.
    private boolean allowsErasedParameters(DeclarationOptions declaring) {
        return declaring.allowErasedParameters() && options.allowErasedParameters();
    }

    private List<JavaValueType> parameters(Executable executable, DeclarationOptions declaring) {
        var parameterTypes = executable.getParameterTypes();
        var parameters = new ArrayList<JavaValueType>();
        for (var index = 0; index < parameterTypes.length; index++) {
            var nullable = Nullness.isParameterNullable(executable, index, declaring);
            parameters.add(valueTypes.of(parameterTypes[index], nullable));
        }
        return parameters;
    }

    /// Returns whether `method` takes or returns a struct record: scripts see no such member until records cross
    /// the Java boundary (milestone 4 design 8.2).
    private static boolean mentionsStructRecord(JavaMethod method) {
        return method.result() instanceof JavaValueType.StructRecord || mentionsStructRecord(method.parameters());
    }

    private static boolean mentionsStructRecord(List<JavaValueType> types) {
        return types.stream().anyMatch(JavaValueType.StructRecord.class::isInstance);
    }

    /// Returns this class's declaration, then those of its declared supertypes, nearest first.
    private List<DeclarationOptions> declaringOrder() {
        var order = new ArrayList<DeclarationOptions>();
        order.add(options);
        order.addAll(declaredSupertypes);
        return order;
    }

    /// A method declared by a declared class.
    private record MethodDeclaration(Method method, DeclarationOptions declaring) {}
}
