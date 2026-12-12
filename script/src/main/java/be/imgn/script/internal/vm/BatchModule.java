package be.imgn.script.internal.vm;

import java.util.List;

/// What the installation checks of a compiled module read (design 7.3, milestone 6 design 6.5, 7.2), for checking
/// a list of modules before any is installed (milestone 7 design 10.1 phase 1).
///
/// @param name the module's name
/// @param moduleInterface its interface, which the modules after it in the list import
/// @param linkedModules the modules it imports or links
/// @param interfaceUses the fingerprints of the definitions of other modules it uses
/// @param dependencies the global definitions it uses
/// @param publications the paths it publishes or replaces
/// @param publicationUses the fingerprints of the publications of other modules it uses
public record BatchModule(
        String name,
        ModuleInterface moduleInterface,
        List<String> linkedModules,
        List<DefinitionFingerprint> interfaceUses,
        List<Dependency> dependencies,
        List<Publication> publications,
        List<DefinitionFingerprint> publicationUses) {

    public BatchModule {
        linkedModules = List.copyOf(linkedModules);
        interfaceUses = List.copyOf(interfaceUses);
        dependencies = List.copyOf(dependencies);
        publications = List.copyOf(publications);
        publicationUses = List.copyOf(publicationUses);
    }
}
