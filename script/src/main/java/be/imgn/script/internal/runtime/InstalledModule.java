package be.imgn.script.internal.runtime;

import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.vm.ModuleStateSchema;
import java.util.ArrayList;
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
/// @param links what its units and the modules that import it link of it: its cells, the immortal values of its
///     functions and the script call sites of its exported functions (milestone 6 design 6.6)
/// @param schema its state schema (milestone 7 design 7.3), which the compiled module carries
/// @param installation the number of its installation, which orders its handlers among the others (milestone 6
///     design 9.5): the order in which installations began, or its position after a restore (milestone 7 design
///     10.2)
/// @param state whether its initialiser has returned
/// @param compiled the compiled module it is an installation of, whose interface uses and linkage a reload checks
///     and replaces (milestone 7 design 11.3)
/// @param cells the cells of its variables, in the order of its state schema: by variable in declaration order, a
///     compound variable's by scalar in layout order ([VmRoots#cellsOf(InstalledModule)])
record InstalledModule(
        String name,
        ScriptClassLoader loader,
        Map<String, HostCalls.ExportedCall> exportedFunctions,
        ModuleLinks links,
        ModuleStateSchema schema,
        long installation,
        State state,
        CompilationResult compiled,
        List<Object> cells) {

    InstalledModule {
        exportedFunctions = Map.copyOf(exportedFunctions);
        cells = List.copyOf(cells);
    }

    /// Returns the module being installed whose cells are those `links` records under the cell names of `schema`'s
    /// variables, its unit linked.
    static InstalledModule installing(
            String name,
            ScriptClassLoader loader,
            Map<String, HostCalls.ExportedCall> exportedFunctions,
            ModuleLinks links,
            ModuleStateSchema schema,
            long installation,
            CompilationResult compiled) {
        return new InstalledModule(
                name,
                loader,
                exportedFunctions,
                links,
                schema,
                installation,
                State.INSTALLING,
                compiled,
                cellsOf(schema, links));
    }

    /// Returns this module in the state `newState`.
    InstalledModule withState(State newState) {
        return new InstalledModule(
                name, loader, exportedFunctions, links, schema, installation, newState, compiled, cells);
    }

    /// Returns the cells `links` records under the cell names of `schema`'s variables, in the schema's order.
    private static List<Object> cellsOf(ModuleStateSchema schema, ModuleLinks links) {
        var cells = new ArrayList<Object>();
        for (var variable : schema.variables()) {
            for (var cellName : variable.cellNames()) {
                cells.add(links.cell(cellName));
            }
        }
        return cells;
    }

    /// The installation state of a module.
    enum State {
        /// The name is reserved and the initialiser runs.
        INSTALLING,
        /// The initialiser has returned: the module is part of the VM.
        INSTALLED
    }
}
