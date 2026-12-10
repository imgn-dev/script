package be.imgn.script.internal.semantics;

/// A field of a [BoundPattern.Struct] and the pattern its value must match.
///
/// @param field the struct's field
/// @param pattern the pattern of its value
public record BoundFieldPattern(FieldSymbol field, BoundPattern pattern) {}
