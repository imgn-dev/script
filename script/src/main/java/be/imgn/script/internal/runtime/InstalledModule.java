package be.imgn.script.internal.runtime;

import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.vm.ModuleStateSchema;
import java.util.List;
import java.util.Map;

/// A module in a VM's module table (design 2.5): its name is taken from the moment it is reserved, while its
/// initialiser runs, and its functions are reachable once it is installed.
///
/// @param name the module's name
/// @param loader the class loader of its unit
/// @param exportedFunctions each exported function, by name, with the VM's call site targeting its method (design
///     5.1): the host calls through them, never through the module class directly; a function with a compound type
///     has none (milestone 4 design 8.3)
/// @param rootCells the cells of its module variables that hold counted references to storages, the roots of a
///     recount (milestone 5 design 2.3)
/// @param links what its units and the modules that import it link of it: its cells, the immortal values of its
///     functions and the script call sites of its exported functions (milestone 6 design 6.6)
/// @param schema its state schema (milestone 7 design 7.3), which the compiled module carries
/// @param installation the number of its installation, which orders its handlers among the others (milestone 6
///     design 9.5): the order in which installations began, or its position after a restore (milestone 7 design
///     10.2)
/// @param state whether its initialiser has returned
/// @param compiled the compiled module it is an installation of, whose interface uses and linkage a reload checks
///     and replaces (milestone 7 design 11.3)
record InstalledModule(
        String name,
        ScriptClassLoader loader,
        Map<String, HostCalls.ExportedCall> exportedFunctions,
        List<VmRuntime.RootCell> rootCells,
        ModuleLinks links,
        ModuleStateSchema schema,
        long installation,
        State state,
        CompilationResult compiled) {

    InstalledModule {
        exportedFunctions = Map.copyOf(exportedFunctions);
        rootCells = List.copyOf(rootCells);
    }

    /// Returns this module in the state `newState`.
    InstalledModule withState(State newState) {
        return new InstalledModule(
                name, loader, exportedFunctions, rootCells, links, schema, installation, newState, compiled);
    }

    /// The installation state of a module.
    enum State {
        /// The name is reserved and the initialiser runs.
        INSTALLING,
        /// The initialiser has returned: the module is part of the VM.
        INSTALLED
    }
}
