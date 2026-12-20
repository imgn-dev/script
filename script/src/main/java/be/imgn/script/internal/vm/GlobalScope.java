package be.imgn.script.internal.vm;

import be.imgn.script.internal.java.JavaClasses;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// The global definitions a compilation resolves names against (design 3.1), and the interfaces of the
/// installed modules it may import (milestone 6 design 6.4): a VM's live definitions, or a snapshot of them
/// taken for compiling on another thread (design 7.1), with the Java classes of the VM's engine (milestone 3
/// plan, amendment 2).
public interface GlobalScope {

    /// A scope without any definition, of an engine that declares no class.
    GlobalScope EMPTY = new DefinitionTable().snapshot();

    /// Returns the definition of `path`, or `null` if there is none.
    @Nullable
    DefinitionRecord lookup(String path);

    /// Returns whether `path` is a namespace: a proper prefix of a defined path, such as `character` and
    /// `character.current` when `character.current.MOD` is defined.
    boolean isNamespace(String path);

    /// Returns every definition, in definition order (design 4.1).
    List<DefinitionRecord> definitions();

    /// Returns the interface of the installed module named `moduleName`, or `null` if no module of that name is
    /// installed (milestone 6 design 6.4): one whose initialiser runs, or whose installation failed, has none.
    @Nullable
    ModuleInterface moduleInterface(String moduleName);

    /// Returns the interfaces of the installed modules, in the order they were installed.
    List<ModuleInterface> moduleInterfaces();

    /// Returns the name of the module the host permits to replace the function at `path` (milestone 6 design
    /// 7.3), or `null` if it permits none.
    @Nullable
    String replacementPermission(String path);

    /// Returns the name of a module of the batch being compiled that publishes `path` (milestone 6 design 6.4)
    /// while the source being compiled does not import it, directly or not, so that the path is not in its
    /// definitions and its use is E0310; `null` otherwise, and always outside a batch.
    @Nullable
    String unorderedPublisher(String path);

    /// Returns the name of a module of the batch being compiled, other than `moduleName`, that publishes `path`
    /// too while `moduleName` does not import it, directly or not, so that publishing it again is E0306; `null`
    /// otherwise, and always outside a batch. A module `moduleName` imports finds the path defined.
    @Nullable
    String otherPublisherInBatch(String path, String moduleName);

    /// Returns the Java classes of the engine the definitions belong to, with their members: what generated code
    /// may name besides the runtime library, and the class hierarchy its stack maps are computed from.
    JavaClasses javaClasses();

    /// Returns the events of the engine the definitions belong to (milestone 6 design 9.1), which scripts reach
    /// through `events`, in a namespace of their own.
    EngineEvents events();

    /// Returns whether the engine the definitions belong to has the built-in random generator, which scripts reach
    /// through `random`: without it, every use of `random` is E0314.
    boolean builtInRandom();

    /// Returns the number of ticks per second of the engine the definitions belong to, whose clock then counts
    /// whole ticks, or 0 if its clock counts seconds, where `wait n ticks` is E0315.
    int ticksPerSecond();

    /// Returns the host's description of the definition at `path`, of the engine or the host, or `null` if it has
    /// none: what `VmDefinitions` lists, never part of compilation.
    @Nullable
    HostDescription description(String path);
}
