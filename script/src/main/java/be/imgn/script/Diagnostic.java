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
/// @param sourceLine the text of the source line where the problem starts, without its line terminator
/// @since 0.1.0
public record Diagnostic(Severity severity, String code, String message, SourceLocation location, String sourceLine) {

    /// Creates a diagnostic.
    ///
    /// @throws NullPointerException if any argument is `null`
    /// @since 0.1.0
    public Diagnostic {
        requireNonNull(severity, "severity");
        requireNonNull(code, "code");
        requireNonNull(message, "message");
        requireNonNull(location, "location");
        requireNonNull(sourceLine, "sourceLine");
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

    /// Returns the diagnostic in the multi-line form a terminal shows: a header with the severity, code and message,
    /// the location, and the source line with the problem marked by carets.
    ///
    /// ```
    /// error[E0202]: operator '+' cannot be applied to 'i32' and 'f32'
    ///   --> combat.script:12:17
    ///    |
    /// 12 |     let total = base + bonus;
    ///    |                 ^^^^^^^^^^^^
    /// ```
    ///
    /// The carets cover the part of the problem on its first line, at least one character. A source line longer
    /// than 120 characters is shown as a window around the problem, with `...` marking the cut ends. The caret line
    /// copies the tabs of the source line, so the carets line up in a terminal, except after characters that the
    /// terminal shows twice as wide, such as most CJK characters and emoji.
    ///
    /// @return this diagnostic as several lines of text, each ending with a line feed
    /// @since 0.1.0
    public String render() {
        return DiagnosticRendering.render(this);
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
