package be.imgn.script.internal.syntax;

import org.jspecify.annotations.Nullable;

/// A field of a struct declaration: `name: type`, optionally followed by `= default` (milestone 4 design 1.1).
///
/// @param name the field's name
/// @param nameSpan where its name is written
/// @param type its type
/// @param defaultValue the expression after `=`, or `null` without a default
public record FieldDeclaration(
        String name,
        SourceSpan nameSpan,
        TypeSyntax type,
        @Nullable Expression defaultValue) {}
