package be.imgn.script.internal.syntax;

import org.jspecify.annotations.Nullable;

/// A field of a construction: `name: value`, or the shorthand `name`, which reads the variable of that name
/// (milestone 4 design 1.2).
///
/// @param name the field's name
/// @param nameSpan where its name is written
/// @param value the expression after `:`, or `null` for the shorthand
public record FieldInitializer(
        String name, SourceSpan nameSpan, @Nullable Expression value) {}
