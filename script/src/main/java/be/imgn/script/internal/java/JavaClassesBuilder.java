package be.imgn.script.internal.java;

import java.lang.invoke.MethodHandleInfo;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SequencedMap;

/// Builds the [JavaClasses] table of an engine from the declarations made on its builder (milestone 3 design 1.2,
/// 2): the struct records and their checks (milestone 4 design 8.1), the model of each class, the checks of
/// exception mappings and of the members named by `hide` and `expose` against them, the boundary types, the check
/// for classes of one name, the handles of the members of types opened through a lookup (design 5.15), and the
/// initialisation of the declared classes and struct records, last, so that nothing runs host code for an engine
/// that cannot be built.
final class JavaClassesBuilder {

    private JavaClassesBuilder() {}

    static JavaClasses build(
            List<DeclarationOptions> declarations,
            List<StructDeclaration> structDeclarations,
            List<MethodHandles.Lookup> lookups) {
        var declarationsByClass = new LinkedHashMap<Class<?>, DeclarationOptions>();
        var declaredClasses = new LinkedHashMap<Class<?>, DeclaredClass>();
        for (var options : declarations) {
            declarationsByClass.put(options.declaredClass().javaClass(), options);
            declaredClasses.put(options.declaredClass().javaClass(), options.declaredClass());
        }
        requireNoDirectSuperclass(declaredClasses.keySet());
        var structRecords = StructRecordsBuilder.build(structDeclarations, declaredClasses, lookups);
        var valueTypes = new ValueTypes(declaredClasses, structRecords.byClass());
        var models = models(declarationsByClass, valueTypes, new ExceptionMappings(declaredClasses));
        var boundaryTypes = BoundaryTypes.of(models.values(), valueTypes);
        // A struct record is a declared class for everything checked at the class level (milestone 4 design 8.4).
        var classes = new ArrayList<Class<?>>(declaredClasses.keySet());
        classes.addAll(structRecords.byClass().keySet());
        var reachableClasses = ReachableClasses.of(classes, boundaryTypes);
        if (!lookups.isEmpty()) {
            findHostMembers(models.values(), structRecords.byClass().keySet());
        }
        ClassInitialisation.initialise(classes);
        return new JavaClasses(models, structRecords, boundaryTypes, reachableClasses);
    }

    /// Checks that no class opened through a lookup extends a declared class that generated code names directly:
    /// it holds the former as [Object] ([HostLookups#carrierOf(Class)]), which the verifier would not take where
    /// scripts pass it as the latter.
    ///
    /// @throws IllegalStateException if one does
    private static void requireNoDirectSuperclass(Collection<Class<?>> declaredClasses) {
        for (var declared : declaredClasses) {
            if (!HostLookups.needsLookup(declared)) {
                continue;
            }
            for (var superclass : Supertypes.superclassChain(declared)) {
                if (declaredClasses.contains(superclass) && !HostLookups.needsLookup(superclass)) {
                    throw new IllegalStateException("cannot build the engine: " + declared.getName()
                            + ", which scripts reach through a lookup, extends the declared class "
                            + superclass.getName() + ", which they reach directly; make " + declared.getName()
                            + " public and its package exported, or do not declare " + superclass.getName());
                }
            }
        }
    }

    /// Finds the handle of every member that generated code reaches through one ([HostLookups#isHostMember],
    /// [HostLookups#isHostRecord]), so that the engine fails to build if its lookups cannot reach one, and no
    /// script code finds one later, at whatever depth its first use runs. Without lookups, the engine builder has
    /// refused every type that would need one, and nothing is found.
    ///
    /// @throws IllegalStateException if one cannot be reached
    private static void findHostMembers(Collection<ClassModel> models, Collection<Class<?>> records) {
        for (var model : models) {
            var members = new ArrayList<JavaMember>(model.constructors());
            model.methods().values().forEach(members::addAll);
            members.addAll(model.fields().values());
            for (var member : members) {
                if (HostLookups.isHostMember(member)) {
                    var _ = HostLookups.handleOf(member, false);
                    if (member instanceof JavaField field && field.writable()) {
                        var _ = HostLookups.handleOf(member, true);
                    }
                }
            }
        }
        for (var record : records) {
            if (HostLookups.isHostRecord(record)) {
                var _ = HostLookups.handleOf(
                        MethodHandleInfo.REF_newInvokeSpecial,
                        record,
                        "<init>",
                        HostLookups.canonicalConstructorType(record));
                for (var component : record.getRecordComponents()) {
                    var _ = HostLookups.handleOf(
                            MethodHandleInfo.REF_invokeVirtual,
                            record,
                            component.getName(),
                            MethodType.methodType(component.getType()));
                }
            }
        }
    }

    private static SequencedMap<Class<?>, ClassModel> models(
            Map<Class<?>, DeclarationOptions> declarationsByClass,
            ValueTypes valueTypes,
            ExceptionMappings exceptionMappings) {
        var models = new LinkedHashMap<Class<?>, ClassModel>();
        for (var options : declarationsByClass.values()) {
            var builder = new ClassModelBuilder(options, declarationsByClass, valueTypes, exceptionMappings);
            var model = builder.build();
            ExceptionMappings.requireVisible(options, model, builder.visibleExecutableDeclarations());
            builder.requireExposedMembersFound();
            models.put(options.declaredClass().javaClass(), model);
        }
        return models;
    }
}
