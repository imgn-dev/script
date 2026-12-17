package be.imgn.script;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.syntax.SourceText;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/// A problem the compiler found in a script: an error, which prevents the script from being loaded, or a warning.
///
/// The code is stable across versions (`E0201` for an error, `W0001` for a warning); the message is meant for people
/// and may be reworded. [#codes()] lists every code, as `docs/DIAGNOSTICS.md` does.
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

    /// Returns an error the host reports in a script, at `location`, under a code of its own: for example a value
    /// a module declares that the host's validation rejects, at the declaration [Export#location()] gives. Its
    /// [#render()] shows the line of `source`, the source `location` is in, with the problem marked by carets, as
    /// the compiler's diagnostics do.
    ///
    /// ```java
    /// var error = Diagnostic.error(export.location(), "MONSTER01", "a monster needs some health", source);
    /// System.err.print(error.render());
    /// ```
    ///
    /// @param location where the problem is
    /// @param code the host's code for the problem, such as `MONSTER01`: a code of its own, which the
    ///     compiler's `E` and `W` codes do not collide with unless the host chooses one of their form
    /// @param message the human-readable description
    /// @param source the source `location` is in, whose line it shows; an empty line if `location` is past its end
    /// @return the error
    /// @throws NullPointerException if an argument is `null`
    /// @throws IllegalArgumentException if `code` or `message` is blank, or `location` names another source than
    ///     `source`
    /// @since 0.1.0
    public static Diagnostic error(SourceLocation location, String code, String message, Source source) {
        requireNonNull(location, "location");
        requireNonNull(code, "code");
        requireNonNull(message, "message");
        requireNonNull(source, "source");
        if (code.isBlank() || message.isBlank()) {
            throw new IllegalArgumentException("a diagnostic needs a code and a message");
        }
        if (!location.sourceName().equals(source.name())) {
            throw new IllegalArgumentException(
                    "the location is in '" + location.sourceName() + "', not in the source '" + source.name() + "'");
        }
        var text = new SourceText(source.name(), source.text());
        var sourceLine = location.line() <= text.lineOf(text.length()) ? text.lineText(location.line()) : "";
        return new Diagnostic(Severity.ERROR, code, message, location, sourceLine);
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

    /// Returns every code the compiler can report, in increasing order, errors before warnings, each with its
    /// severity and title: the stable list a host or a tool shows, links to or filters by. A code never changes
    /// meaning: a later version may add codes and may stop reporting one, but never gives a code to another
    /// problem. The titles are those of `docs/DIAGNOSTICS.md`, which documents each code.
    ///
    /// @return the codes, an immutable list
    /// @since 0.1.0
    public static List<Code> codes() {
        return Arrays.stream(DiagnosticCode.values())
                .map(code -> new Code(code.code(), code.severity(), code.title()))
                .sorted(Comparator.comparing(Code::code))
                .toList();
    }

    /// A code the compiler can report ([#codes()]).
    ///
    /// @param code the code, such as `E0201` or `W0001`
    /// @param severity whether the compiler reports it as an error or a warning
    /// @param title a few words naming the problem, such as `unknown name` for `E0201`
    /// @since 0.1.0
    public record Code(String code, Severity severity, String title) {

        /// Creates a code.
        ///
        /// @throws NullPointerException if an argument is `null`
        /// @since 0.1.0
        public Code {
            requireNonNull(code, "code");
            requireNonNull(severity, "severity");
            requireNonNull(title, "title");
        }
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
