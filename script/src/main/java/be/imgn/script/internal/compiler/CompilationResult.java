package be.imgn.script.internal.compiler;

import be.imgn.script.Diagnostic;
import be.imgn.script.Source;
import be.imgn.script.internal.layout.LayoutDescription;
import be.imgn.script.internal.vm.DefinitionFingerprint;
import be.imgn.script.internal.vm.Dependency;
import be.imgn.script.internal.vm.ModuleInterface;
import be.imgn.script.internal.vm.ModuleStateSchema;
import be.imgn.script.internal.vm.ModuleStateSchema.Variable;
import be.imgn.script.internal.vm.Publication;
import java.lang.constant.MethodTypeDesc;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// What compiling one module or snippet produced: its diagnostics, and its classes, linkage list and
/// dependencies when there was no error.
///
/// @param moduleName the module's name, or `<snippet>` for a snippet, which names its class loader
/// @param sourceName the name of the source it was compiled from
/// @param diagnostics every error and warning, in report order
/// @param classes the generated classes; empty when there is an error
/// @param linkage the VM objects the classes use, which installation resolves; entry `i` is the object their
///     linkage constants of index `i` load (design 2.4)
/// @param dependencies the global definitions the unit uses, with the signatures it was compiled against, in
///     the order of their first use in the source (design 4.2); empty when there is an error
/// @param exportedFunctions the exported functions of a module, in source order; empty for a snippet and when
///     there is an error
/// @param layouts the layouts of the types a module declares, in declaration order (milestone 4 design 7.1),
///     which with the module variables' cells in [#linkage()], one per scalar and named after its path
///     (`player$position$x`), say how the module's values are stored; empty for a snippet and when there is an
///     error
/// @param valueCallTypes the method types of the calls through function values its classes make,
///     `(FunctionValue, P...)R` (milestone 6 design 2.3), whose shapes installation pre-links; empty when there
///     is an error
/// @param moduleInterface the interface of a module, its exports with their signatures, layouts and constant
///     values (milestone 6 design 6.4), which installation adds to the VM's definitions once the initialiser
///     returns; `null` for a snippet and when there is an error
/// @param linkedModules the names of the modules a module imports, then of any other whose definitions it links
///     (a module whose function a constant of an imported module names), each once; installation refuses the
///     module unless each is installed; empty for a snippet and when there is an error
/// @param interfaceUses the interface fingerprint of each definition of another module the module uses, as the
///     interface it was compiled against has it, in the order of first use (milestone 6 design 6.5): the
///     exports it names, then the functions, methods and operators it calls or takes as values and the
///     variables it reads; installation refuses the module unless each is unchanged; empty for a snippet and
///     when there is an error
/// @param publications the definitions a module publishes into the global scope (milestone 6 design 7.2), in
///     source order, with the function each replaces with the host's permission (7.3); installation checks that
///     their paths are still free, or still permitted, reserves them while the initialiser runs and defines them
///     when it returns; empty for a snippet and when there is an error
/// @param publicationUses the interface fingerprint of each publication of another module the module uses, by
///     path, in the order of first use (milestone 6 design 6.5); installation refuses the module unless each is
///     still published with an equal fingerprint, by the same module for anything but a function; empty for a
///     snippet and when there is an error
/// @param stateSchema the state schema of a module (milestone 7 design 7.3): its variables, the layouts of its
///     types with their defaults, its function table and their deep layout fingerprints, which saving,
///     restoring and reloading read and each installation holds; `null` for a snippet and when there is an
///     error
/// @param source the source of a module, which the console checks again to bind a snippet in the module's scope
///     (milestone 9 design 5.2); `null` for a snippet and when there is an error
/// @param consoleResult the hidden module variable of a console snippet with a value (milestone 9 design 5.2),
///     which its unit's cells of that name hold once it ran: its type and the names of its cells, in layout
///     order; `null` for any other unit, a console snippet without a value, and when there is an error
public record CompilationResult(
        String moduleName,
        String sourceName,
        List<Diagnostic> diagnostics,
        List<GeneratedClass> classes,
        List<LinkageRequest> linkage,
        List<Dependency> dependencies,
        List<ExportedFunction> exportedFunctions,
        List<LayoutDescription> layouts,
        List<MethodTypeDesc> valueCallTypes,
        @Nullable ModuleInterface moduleInterface,
        List<String> linkedModules,
        List<DefinitionFingerprint> interfaceUses,
        List<Publication> publications,
        List<DefinitionFingerprint> publicationUses,
        @Nullable ModuleStateSchema stateSchema,
        @Nullable Source source,
        @Nullable Variable consoleResult) {

    public CompilationResult {
        publications = List.copyOf(publications);
        publicationUses = List.copyOf(publicationUses);
        linkedModules = List.copyOf(linkedModules);
        interfaceUses = List.copyOf(interfaceUses);
        diagnostics = List.copyOf(diagnostics);
        classes = List.copyOf(classes);
        linkage = List.copyOf(linkage);
        dependencies = List.copyOf(dependencies);
        exportedFunctions = List.copyOf(exportedFunctions);
        layouts = List.copyOf(layouts);
        valueCallTypes = List.copyOf(valueCallTypes);
    }

    /// Returns the result of a compilation that produced no class, because of its errors.
    static CompilationResult failed(String moduleName, String sourceName, List<Diagnostic> diagnostics) {
        return new CompilationResult(
                moduleName,
                sourceName,
                diagnostics,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                null,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                null,
                null,
                null);
    }

    public boolean hasErrors() {
        return diagnostics.stream().anyMatch(diagnostic -> diagnostic.severity() == Diagnostic.Severity.ERROR);
    }
}
