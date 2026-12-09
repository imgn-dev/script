package be.imgn.script.internal.vm;

import be.imgn.script.internal.java.JavaClasses;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// The global definitions a compilation resolves names against (design 3.1): a VM's live definitions, or a snapshot
/// of them taken for compiling on another thread (design 7.1), with the Java classes of the VM's engine (milestone 3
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

    /// Returns the Java classes of the engine the definitions belong to, with their members: what generated code
    /// may name besides the runtime library, and the class hierarchy its stack maps are computed from.
    JavaClasses javaClasses();
}
