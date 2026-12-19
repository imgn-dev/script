package be.imgn.script.internal.java;

import be.imgn.script.internal.runtime.support.ExceptionMapping;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandles;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SequencedMap;
import java.util.SortedMap;

/// The Java classes an engine declares, with the members scripts can use (milestone 3 design 2): computed from
/// reflection when the engine is built, then immutable, shared by every VM of the engine and read by the compiler
/// on any thread. Compilation never calls into host classes.
public final class JavaClasses implements ClassLookup {

    /// The table of an engine that declares no class.
    public static final JavaClasses EMPTY =
            new JavaClasses(new LinkedHashMap<>(), StructRecords.EMPTY, List.of(), ReachableClasses.runtimeOnly());

    private final SequencedMap<Class<?>, ClassModel> modelsByClass;
    private final StructRecords structRecords;
    private final List<Class<?>> boundaryTypes;
    private final SortedMap<String, Class<?>> reachableClasses;
    private final StackMapHierarchy stackMapHierarchy;
    private final Map<MappingKey, ExceptionMapping> exceptionMappings;

    /// The Java enum mapped to each script enum, by the enum's module and name (`monsters.Element`).
    private final Map<String, Class<?>> enumMappings;

    /// The lookups through which the host opens types that are not public to scripts (design 5.15).
    private final List<MethodHandles.Lookup> lookups;

    JavaClasses(
            SequencedMap<Class<?>, ClassModel> modelsByClass,
            StructRecords structRecords,
            List<Class<?>> boundaryTypes,
            SortedMap<String, Class<?>> reachableClasses) {
        this.modelsByClass = Collections.unmodifiableSequencedMap(new LinkedHashMap<>(modelsByClass));
        this.boundaryTypes = List.copyOf(boundaryTypes);
        this.structRecords = structRecords;
        this.reachableClasses = reachableClasses;
        var classes = new ArrayList<Class<?>>(this.modelsByClass.keySet());
        classes.addAll(structRecords.byClass().keySet());
        this.stackMapHierarchy = StackMapHierarchy.of(classes, this.boundaryTypes);
        this.exceptionMappings = exceptionMappingsOf(this.modelsByClass.values());
        this.enumMappings = Map.of();
        this.lookups = List.of();
    }

    private JavaClasses(JavaClasses classes, Map<String, Class<?>> enumMappings, List<MethodHandles.Lookup> lookups) {
        this.modelsByClass = classes.modelsByClass;
        this.boundaryTypes = classes.boundaryTypes;
        this.structRecords = classes.structRecords;
        this.reachableClasses = classes.reachableClasses;
        this.stackMapHierarchy = classes.stackMapHierarchy;
        this.exceptionMappings = classes.exceptionMappings;
        this.enumMappings = Map.copyOf(enumMappings);
        this.lookups = List.copyOf(lookups);
    }

    /// Returns this table with the Java enums `enumMappings` maps to script enums, by each script enum's module
    /// and name (`monsters.Element`): the host's mappings (design 5.19), which the compiler checks against the
    /// enums' variants (E0298) and the host's reads and calls use.
    public JavaClasses withEnumMappings(Map<String, Class<?>> enumMappings) {
        return enumMappings.isEmpty() && this.enumMappings.isEmpty()
                ? this
                : new JavaClasses(this, enumMappings, lookups);
    }

    /// Returns this table with the lookups `lookups`, through which the host opens types that are not public to
    /// scripts (design 5.15): the engine checks a host interface that is not public against them.
    public JavaClasses withLookups(List<MethodHandles.Lookup> lookups) {
        return lookups.isEmpty() && this.lookups.isEmpty() ? this : new JavaClasses(this, enumMappings, lookups);
    }

    /// Returns the lookups through which the host opens types that are not public to scripts, in the order it gave
    /// them.
    public List<MethodHandles.Lookup> lookups() {
        return lookups;
    }

    /// Returns the Java enum mapped to the script enum `qualifiedName`, its module's name, a `.` and its own
    /// name (`monsters.Element`), if any.
    public Optional<Class<?>> enumMapping(String qualifiedName) {
        return Optional.ofNullable(enumMappings.get(qualifiedName));
    }

    /// Returns the Java enum mapped to each script enum, by the enum's module and name.
    public Map<String, Class<?>> enumMappings() {
        return enumMappings;
    }

    /// Computes the table of the classes `declarations` declare, in declaration order, and initialises those
    /// classes.
    ///
    /// @throws IllegalStateException if a declaration maps exceptions for a method or constructor that is not
    ///     visible, or if two classes scripts can reach have the same binary name
    public static JavaClasses of(List<DeclarationOptions> declarations) {
        return of(declarations, List.of());
    }

    /// Computes the table of the classes `declarations` declare and of the records `structDeclarations` declare
    /// or map as structs (milestone 4 design 8.1), each in declaration order, and initialises those classes and
    /// records.
    ///
    /// @throws IllegalArgumentException if a struct declaration is invalid
    /// @throws IllegalStateException if a declaration maps exceptions for a method or constructor that is not
    ///     visible, or if two classes scripts can reach have the same binary name
    public static JavaClasses of(List<DeclarationOptions> declarations, List<StructDeclaration> structDeclarations) {
        return of(declarations, structDeclarations, List.of());
    }

    /// Computes the table as [#of(List, List)] does, on an engine whose builder was given `lookups`, against which
    /// the records declared or mapped as structs are checked (design 5.15); the table does not keep them
    /// ([#withLookups(List)]).
    ///
    /// @throws IllegalArgumentException if a struct declaration is invalid
    /// @throws IllegalStateException as [#of(List, List)] does, if a member of a type opened through a lookup
    ///     cannot be reached, or if such a class extends a declared class that is public
    public static JavaClasses of(
            List<DeclarationOptions> declarations,
            List<StructDeclaration> structDeclarations,
            List<MethodHandles.Lookup> lookups) {
        return declarations.isEmpty() && structDeclarations.isEmpty()
                ? EMPTY
                : JavaClassesBuilder.build(declarations, structDeclarations, lookups);
    }

    /// Returns the declared classes, in declaration order.
    public List<DeclaredClass> declaredClasses() {
        return modelsByClass.values().stream().map(ClassModel::declaredClass).toList();
    }

    /// Returns the model of the declared class `javaClass`, if it is declared.
    public Optional<ClassModel> model(Class<?> javaClass) {
        return Optional.ofNullable(modelsByClass.get(javaClass));
    }

    /// Returns the model of `declaredClass`.
    ///
    /// @throws IllegalArgumentException if this table does not declare it
    public ClassModel model(DeclaredClass declaredClass) {
        var model = modelsByClass.get(declaredClass.javaClass());
        if (model == null || !model.declaredClass().equals(declaredClass)) {
            throw new IllegalArgumentException(declaredClass.javaClass().getName() + " is not declared as '"
                    + declaredClass.scriptName() + "' on this engine");
        }
        return model;
    }

    @Override
    public Optional<DeclaredClass> declaredClassOf(Class<?> javaClass) {
        return model(javaClass).map(ClassModel::declaredClass);
    }

    /// Returns the records the engine declares or maps as structs (milestone 4 design 8.1).
    public StructRecords structRecords() {
        return structRecords;
    }

    /// Returns the boundary types (design 2.4), sorted by name: the undeclared classes the visible members mention
    /// that script code can access, element types for arrays.
    public List<Class<?>> boundaryTypes() {
        return boundaryTypes;
    }

    /// Returns the classes script code can reach, by binary name: the compiler-runtime list, the declared classes
    /// and the boundary types, each name standing for one class. The map is immutable, and every script class
    /// loader of the engine shares it.
    public SortedMap<String, Class<?>> reachableClasses() {
        return reachableClasses;
    }

    /// Returns the class hierarchy from which the Class-File API computes the stack map frames of the engine's
    /// generated classes, and verifies them (design 8.1): restricted to the classes generated code may name.
    public ClassHierarchyResolver classHierarchyResolver() {
        return stackMapHierarchy.resolver();
    }

    /// Returns the superclasses of the class `type` in the hierarchy of [#classHierarchyResolver()], nearest first
    /// and without [Object]: those a stack map frame may name where two paths that hold `type` and one of its
    /// subclasses meet. Empty for an interface, or a class that hierarchy does not describe.
    public List<ClassDesc> stackMapSuperclasses(ClassDesc type) {
        return stackMapHierarchy.superclassesOf(type);
    }

    /// Returns the exception mapping of the method or constructor `name` (`<init>`) of descriptor `descriptor`, as
    /// scripts see it through `seenThrough` (design 6.2, plan amendment 36): the runtime object the handlers of
    /// its calls test exceptions against (design 7.5). The engine creates one per distinct mapping when it is
    /// built, and its VMs share them.
    ///
    /// @throws IllegalArgumentException if `seenThrough` has no such member, or if it maps no exception
    public ExceptionMapping exceptionMapping(DeclaredClass seenThrough, String name, MethodTypeDesc descriptor) {
        var mapping = exceptionMappings.get(new MappingKey(seenThrough.javaClass(), name, descriptor));
        if (mapping == null) {
            throw new IllegalArgumentException(seenThrough.scriptName() + " has no member " + name + descriptor
                    + " that maps exceptions to results");
        }
        return mapping;
    }

    /// Creates the exception mapping of each mapped method and constructor of `models`, by the class it is seen
    /// through, its name and its descriptor; members whose mapped types are the same share one.
    private static Map<MappingKey, ExceptionMapping> exceptionMappingsOf(Collection<ClassModel> models) {
        var mappingsByInfo = new HashMap<ExceptionMappingInfo, ExceptionMapping>();
        var mappings = new HashMap<MappingKey, ExceptionMapping>();
        for (var model : models) {
            var members = new ArrayList<>(model.constructors());
            model.methods().values().forEach(members::addAll);
            for (var member : members) {
                var info = member.exceptionMapping();
                if (info != null) {
                    var mapping = mappingsByInfo.computeIfAbsent(
                            info, mapped -> new ExceptionMapping(mapped.exceptionTypes()));
                    var key = new MappingKey(model.declaredClass().javaClass(), member.name(), member.descriptor());
                    mappings.put(key, mapping);
                }
            }
        }
        return Map.copyOf(mappings);
    }

    /// A method or constructor seen through a declared class.
    private record MappingKey(Class<?> seenThrough, String name, MethodTypeDesc descriptor) {}
}
