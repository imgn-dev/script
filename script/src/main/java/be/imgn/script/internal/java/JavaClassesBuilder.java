package be.imgn.script.internal.java;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SequencedMap;

/// Builds the [JavaClasses] table of an engine from the declarations made on its builder (milestone 3 design 1.2,
/// 2): the model of each class, the checks of exception mappings and of the members named by `hide` and `expose`
/// against them, the boundary types, the check for classes of one name, and the initialisation of the declared
/// classes, last, so that nothing runs host code for an engine that cannot be built.
final class JavaClassesBuilder {

    private JavaClassesBuilder() {}

    static JavaClasses build(List<DeclarationOptions> declarations) {
        var declarationsByClass = new LinkedHashMap<Class<?>, DeclarationOptions>();
        var declaredClasses = new LinkedHashMap<Class<?>, DeclaredClass>();
        for (var options : declarations) {
            declarationsByClass.put(options.declaredClass().javaClass(), options);
            declaredClasses.put(options.declaredClass().javaClass(), options.declaredClass());
        }
        var valueTypes = new ValueTypes(declaredClasses);
        var models = models(declarationsByClass, valueTypes, new ExceptionMappings(declaredClasses));
        var boundaryTypes = BoundaryTypes.of(models.values(), valueTypes);
        var reachableClasses = ReachableClasses.of(declaredClasses.keySet(), boundaryTypes);
        ClassInitialisation.initialise(List.copyOf(declaredClasses.values()));
        return new JavaClasses(models, boundaryTypes, reachableClasses);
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
