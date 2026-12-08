package be.imgn.script;

import static java.util.Objects.requireNonNull;

/// A problem the compiler found in a script: an error, which prevents the script from being loaded, or a warning.
///
/// The code is stable across versions (`E0201` for an error, `W0001` for a warning); the message is meant for people
/// and may be reworded. `docs/DIAGNOSTICS.md` lists every code.
///
/// @param severity whether this is an error or a warning
/// @param code the stable diagnostic code
/// @param message the human-readable description
/// @param location where in the source the problem is
/// @since 0.1.0
public record Diagnostic(Severity severity, String code, String message, SourceLocation location) {

    /// Creates a diagnostic.
    ///
    /// @throws NullPointerException if any argument is `null`
    /// @since 0.1.0
    public Diagnostic {
        requireNonNull(severity, "severity");
        requireNonNull(code, "code");
        requireNonNull(message, "message");
        requireNonNull(location, "location");
    }

    /// Returns the diagnostic in the form `name:line:column: error E0202: message`.
    ///
    /// @return a one-line description of this diagnostic
    /// @since 0.1.0
    @Override
    public String toString() {
        return location.sourceName() + ":" + location.line() + ":" + location.column() + ": " + severity.label() + " "
                + code + ": " + message;
    }

    /// The severity of a [Diagnostic].
    ///
    /// @since 0.1.0
    public enum Severity {
        /// A problem that prevents the script from being loaded.
        ///
        /// @since 0.1.0
        ERROR("error"),

        /// A likely mistake that does not prevent loading.
        ///
        /// @since 0.1.0
        WARNING("warning");

        private final String label;

        Severity(String label) {
            this.label = label;
        }

        /// Returns the lower-case name used in rendered diagnostics: `error` or `warning`.
        ///
        /// @return the label of this severity
        /// @since 0.1.0
        public String label() {
            return label;
        }
    }
}
