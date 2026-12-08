package be.imgn.script;

import static java.util.Objects.requireNonNull;

/// A named piece of script text.
///
/// The name identifies the source in diagnostics and stack traces, and by default names the module compiled from it:
/// the part after the last `/`, without a `.script` extension (`scripts/combat.script` is the module `combat`).
///
/// @param name the name of the source, typically a file name or path
/// @param text the script text
/// @since 0.1.0
public record Source(String name, String text) {

    /// Creates a source.
    ///
    /// @throws NullPointerException if `name` or `text` is `null`
    /// @since 0.1.0
    public Source {
        requireNonNull(name, "name");
        requireNonNull(text, "text");
    }

    /// Returns a source with the given name and text.
    ///
    /// @param name the name of the source
    /// @param text the script text
    /// @return the source
    /// @throws NullPointerException if `name` or `text` is `null`
    /// @since 0.1.0
    public static Source of(String name, String text) {
        return new Source(name, text);
    }
}
