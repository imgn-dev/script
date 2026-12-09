package be.imgn.script.internal.semantics;

import be.imgn.script.internal.syntax.SourceSpan;

/// A field of a struct or of a sum type's variant (milestone 4 design 1.1, 2.1). The fields of a positional variant
/// are named by their position: `0`, `1`, ...
///
/// @param name the field's name
/// @param type its type
/// @param span the span of its declaration
public record FieldSymbol(String name, Type type, SourceSpan span) {}
