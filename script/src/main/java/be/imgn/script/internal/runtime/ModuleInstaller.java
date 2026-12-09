package be.imgn.script.internal.runtime;

import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.compiler.GeneratedClass;
import be.imgn.script.internal.runtime.support.Linkage;
import java.util.List;

/// Defines a compiled unit in its own class loader (DESIGN.md 5.3).
final class ModuleInstaller {

    private static final Module ENGINE_MODULE = ModuleInstaller.class.getModule();
    private static final String SUPPORT_PACKAGE = Linkage.class.getPackageName();

    private ModuleInstaller() {}

    /// Creates the unit's loader, gives its unnamed module access to the runtime library, and defines its classes.
    static ScriptClassLoader defineUnit(CompilationResult compiled, List<Object> linkageTable) {
        return defineUnit(compiled.moduleName(), compiled.classes(), linkageTable);
    }

    /// Defines `classes` in a new loader named after `unitName`, whose linkage table is `linkageTable`: a module's
    /// classes, or a generated unit of the runtime's own, such as a call-shape linker ([HostCallShapes]).
    static ScriptClassLoader defineUnit(String unitName, List<GeneratedClass> classes, List<Object> linkageTable) {
        var loader = new ScriptClassLoader(unitName, linkageTable, CompilerRuntime.loadableClasses());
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
