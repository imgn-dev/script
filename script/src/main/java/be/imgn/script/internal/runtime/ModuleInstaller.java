package be.imgn.script.internal.runtime;

import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.compiler.GeneratedClass;
import be.imgn.script.internal.runtime.support.Linkage;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// Defines a compiled unit in its own class loader (`docs/design/05-03-class-loading.md` 5.3).
final class ModuleInstaller {

    private static final Module ENGINE_MODULE = ModuleInstaller.class.getModule();
    private static final String SUPPORT_PACKAGE = Linkage.class.getPackageName();

    private ModuleInstaller() {}

    /// Creates the unit's loader, which resolves `visibleClasses`, gives its unnamed module access to the runtime
    /// library, and defines its classes; its Java calls trap with their exception's message alone for an exception
    /// of one of `plainTrapMessages`.
    static ScriptClassLoader defineUnit(
            CompilationResult compiled,
            List<Object> linkageTable,
            Map<String, Class<?>> visibleClasses,
            Set<Class<? extends RuntimeException>> plainTrapMessages) {
        return defineUnit(compiled.moduleName(), compiled.classes(), linkageTable, visibleClasses, plainTrapMessages);
    }

    /// Defines `classes` in a new loader named after `unitName`, whose linkage table is `linkageTable`: a module's
    /// classes, or a generated unit of the runtime's own, such as a call-shape linker ([HostCallShapes]).
    ///
    /// @param visibleClasses the classes the loader resolves besides the unit's, by binary name: the engine's
    ///     (milestone 3 design 8.1), an immutable map that every loader of the engine shares
    static ScriptClassLoader defineUnit(
            String unitName,
            List<GeneratedClass> classes,
            List<Object> linkageTable,
            Map<String, Class<?>> visibleClasses) {
        return defineUnit(unitName, classes, linkageTable, visibleClasses, Set.of());
    }

    private static ScriptClassLoader defineUnit(
            String unitName,
            List<GeneratedClass> classes,
            List<Object> linkageTable,
            Map<String, Class<?>> visibleClasses,
            Set<Class<? extends RuntimeException>> plainTrapMessages) {
        var loader = new ScriptClassLoader(
                unitName, linkageTable, visibleClasses, UnitPositions.of(classes), plainTrapMessages);
        var unitModule = loader.getUnnamedModule();
        // The support package stays unexported; only this unit's code may use it. On the class path both calls are
        // no-ops, since everything is in unnamed modules.
        ENGINE_MODULE.addExports(SUPPORT_PACKAGE, unitModule);
        // The engine looks up the unit's methods, so its module must read the unit's module.
        ENGINE_MODULE.addReads(unitModule);
        for (var generatedClass : classes) {
            loader.define(generatedClass.binaryName(), generatedClass.classBytes());
        }
        return loader;
    }
}
