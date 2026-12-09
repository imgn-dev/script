package be.imgn.script.internal.syntax;

import java.util.List;

/// A type as written in a script (milestone 4 design 1.1): a name with optional type arguments, followed by `?` when
/// the type is nullable (`string?`, `Option<i32>`), or the empty type `()`.
public sealed interface TypeSyntax {

    /// Returns where the type is written.
    SourceSpan span();

    /// A named type: `i32`, `Monster?`, `Option<Option<i32>>`.
    ///
    /// @param name the type's name
    /// @param arguments the type arguments between `<` and `>`, empty without them
    /// @param nullable whether `?` follows the type
    /// @param span where the type is written, from its name to its `>` or `?`
    record Named(String name, List<TypeSyntax> arguments, boolean nullable, SourceSpan span) implements TypeSyntax {

        public Named {
            arguments = List.copyOf(arguments);
        }

        /// Returns a type written as a single name, without type arguments nor `?`.
        public static Named of(String name, SourceSpan span) {
            return new Named(name, List.of(), false, span);
        }
    }

    /// The empty type `()` (milestone 4 design 3.7).
    ///
    /// @param span where `()` is written
    record Empty(SourceSpan span) implements TypeSyntax {}
}
