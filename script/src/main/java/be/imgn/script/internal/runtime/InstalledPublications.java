package be.imgn.script.internal.runtime;

import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.vm.ModuleExport;
import be.imgn.script.internal.vm.Publication;
import be.imgn.script.internal.vm.PublicationLinks;
import java.lang.invoke.MethodHandle;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/// What the installation of `module`, whose initialiser has returned, links into the global scope for its
/// publications (milestone 6 design 7.2, 7.3): the script call sites of its published functions, the host
/// bridges of those that replace host functions, and the cells of its published variables.
///
/// @param module the installed module
record InstalledPublications(InstalledModule module) implements PublicationLinks {

    @Override
    public MethodHandle functionTarget(Publication publication, boolean forHost) {
        var path = publication.path();
        if (forHost) {
            // A replaced host function's call site takes and returns records, as the function's host bridge does,
            // and maps exceptions as a host function's does; a ScriptTrap passes through unchanged.
            var call = HostCalls.callable(
                    Objects.requireNonNull(module.exportedFunctions().get(path), path));
            return HostFunctions.prepare(call.callSite().getTarget());
        }
        var descriptor = Objects.requireNonNull(publication.descriptor(), path);
        return module.links().callSite(path, descriptor).dynamicInvoker();
    }

    @Override
    public int moduleIndex() {
        return module.links().moduleIndex();
    }

    @Override
    public @Nullable Object variableCell(ModuleExport.VariableExport variable) {
        return Layouts.isCompound(variable.type()) ? null : module.links().cell(variable.name());
    }
}
