package be.imgn.script.internal.syntax;

/// A type as written in a script: a single name (`i32`, `Monster`), followed by `?` when the type is nullable
/// (`string?`, milestone 3 design 3.1). The full type grammar of `docs/language/16-grammar-summary.md` 16 comes
/// with the types that need it.
///
/// @param name the type's name
/// @param nullable whether `?` follows the name
/// @param span where the type is written, `?` included
public record TypeSyntax(String name, boolean nullable, SourceSpan span) {}
