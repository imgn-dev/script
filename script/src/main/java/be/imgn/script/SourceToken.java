package be.imgn.script;

import static java.util.Objects.requireNonNull;

/// A token of a source as an editor highlights it ([SourceAnalysis#tokens()]): what it is and where it is.
///
/// Whitespace is what lies between tokens. A string with interpolations is split into its string parts, each with
/// the `${` or `}` that bounds it, and the tokens of the expressions between them.
///
/// @param kind what the token is
/// @param location where it is written
/// @since 0.1.0
public record SourceToken(Kind kind, SourceLocation location) {

    /// Creates a token.
    ///
    /// @throws NullPointerException if an argument is `null`
    /// @since 0.1.0
    public SourceToken {
        requireNonNull(kind, "kind");
        requireNonNull(location, "location");
    }

    /// What a token is.
    ///
    /// @since 0.1.0
    public enum Kind {
        /// A reserved word (language 3.2), `true`, `false` and `null` included, and the wildcard `_`.
        KEYWORD,
        /// A name.
        IDENTIFIER,
        /// An integer or float literal.
        NUMBER,
        /// A string literal, or a string part of a string with interpolations.
        STRING,
        /// An operator: arithmetic, comparison, logic, assignment and range operators.
        OPERATOR,
        /// Punctuation: brackets, `,`, `;`, `:`, `.`, `->`, `=>` and `?`.
        PUNCTUATION,
        /// A line or block comment.
        COMMENT,
        /// Text that is no token, which the analysis reports.
        BAD
    }
}
