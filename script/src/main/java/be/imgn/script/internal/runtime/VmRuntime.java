package be.imgn.script.internal.runtime;

import be.imgn.script.PrintSink;
import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.runtime.support.VmServices;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/// The internal state of one VM: its services, and the modules installed in it with their class loaders.
///
/// `be.imgn.script.Vm` delegates to it; the script test runner uses it directly, so that tests install modules
/// through exactly the code a host uses.
public final class VmRuntime {

    private final VmServices services;
    private final Set<String> installedModuleNames = new HashSet<>();
    private final List<ScriptClassLoader> unitLoaders = new ArrayList<>();

    public VmRuntime(PrintSink printSink) {
        this.services = new VmServices(printSink);
    }

    public boolean isInstalled(String moduleName) {
        return installedModuleNames.contains(moduleName);
    }

    /// Installs a compiled module and runs its initialiser. Installation is all or nothing (DESIGN.md 5.2):
    /// the module counts as installed only once its initialiser has returned, so after a trap the same name
    /// can be loaded again.
    ///
    /// @throws be.imgn.script.ScriptTrap if the initialiser traps
    public void install(CompilationResult compiled) {
        if (compiled.hasErrors()) {
            throw new IllegalArgumentException("cannot install a module that has errors: " + compiled.moduleName());
        }
        var loader = ModuleInstaller.defineUnit(compiled, List.of(services));
        ModuleInstaller.runInitializer(loader, compiled.moduleName());
        unitLoaders.add(loader);
        installedModuleNames.add(compiled.moduleName());
    }

    /// Returns the class loaders of the installed units; for tests.
    List<ScriptClassLoader> unitLoaders() {
        return List.copyOf(unitLoaders);
    }
}
