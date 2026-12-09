package be.imgn.script.internal.vm;

import java.util.List;
import org.jspecify.annotations.Nullable;

/// The global definitions a compilation resolves names against (design 3.1): a VM's live definitions, or a snapshot
/// of them taken for compiling on another thread (design 7.1).
public interface GlobalScope {

    /// A scope without any definition.
    GlobalScope EMPTY = new DefinitionTable().snapshot();

    /// Returns the definition of `path`, or `null` if there is none.
    @Nullable
    DefinitionRecord lookup(String path);

    /// Returns whether `path` is a namespace: a proper prefix of a defined path, such as `character` and
    /// `character.current` when `character.current.MOD` is defined.
    boolean isNamespace(String path);

    /// Returns every definition, in definition order (design 4.1).
    List<DefinitionRecord> definitions();
}
