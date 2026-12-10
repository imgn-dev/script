package be.imgn.script.internal.java;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SequencedMap;

/// Builds the [JavaClasses] table of an engine from the declarations made on its builder (milestone 3 design 1.2,
/// 2): the struct records and their checks (milestone 4 design 8.1), the model of each class, the checks of
/// exception mappings and of the members named by `hide` and `expose` against them, the boundary types, the check
/// for classes of one name, and the initialisation of the declared classes and struct records, last, so that
/// nothing runs host code for an engine that cannot be built.
final class JavaClassesBuilder {

    private JavaClassesBuilder() {}

    static JavaClasses build(List<DeclarationOptions> declarations, List<StructDeclaration> structDeclarations) {
        var declarationsByClass = new LinkedHashMap<Class<?>, DeclarationOptions>();
        var declaredClasses = new LinkedHashMap<Class<?>, DeclaredClass>();
        for (var options : declarations) {
            declarationsByClass.put(options.declaredClass().javaClass(), options);
            declaredClasses.put(options.declaredClass().javaClass(), options.declaredClass());
        }
        var structRecords = StructRecordsBuilder.build(structDeclarations, declaredClasses);
        var valueTypes = new ValueTypes(declaredClasses, structRecords.byClass());
        var models = models(declarationsByClass, valueTypes, new ExceptionMappings(declaredClasses));
        var boundaryTypes = BoundaryTypes.of(models.values(), valueTypes);
        // A struct record is a declared class for everything checked at the class level (milestone 4 design 8.4).
        var classes = new ArrayList<Class<?>>(declaredClasses.keySet());
        classes.addAll(structRecords.byClass().keySet());
        var reachableClasses = ReachableClasses.of(classes, boundaryTypes);
        ClassInitialisation.initialise(classes);
        return new JavaClasses(models, structRecords, boundaryTypes, reachableClasses);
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
