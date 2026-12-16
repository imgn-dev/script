package be.imgn.script.internal.vm;

import be.imgn.script.internal.semantics.ExpectedResult;
import org.jspecify.annotations.Nullable;

/// What identifies a snippet in the snippet caches (milestone 2 design 6.5): its text, the result expected of it and
/// the module whose scope it is compiled in, if any (milestone 9 design 5.2). No stated type is a key of its own,
/// distinct from every type, and so is a console's result.
///
/// @param text the snippet's text
/// @param expected the result the host expects
/// @param module the module whose scope the snippet is compiled in, `null` for the global scope; a key with a module
///     is only ever in a VM's cache
public record SnippetKey(
        String text, ExpectedResult expected, @Nullable String module) {

    /// Creates the key of a snippet in the global scope.
    public SnippetKey(String text, ExpectedResult expected) {
        this(text, expected, null);
    }
}
