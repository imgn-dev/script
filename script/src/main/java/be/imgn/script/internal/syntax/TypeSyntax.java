package be.imgn.script.internal.syntax;

/// A type as written in a script. Milestone 1 types are single names (`i32`, `string`); the full type grammar of
/// LANGUAGE.md 16 comes with the types that need it.
///
/// @param name the type's name
/// @param span where the type is written
public record TypeSyntax(String name, SourceSpan span) {}
