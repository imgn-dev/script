package be.imgn.script.internal.syntax;

import java.util.List;

/// `struct Name { field: type, ... }` at the top level of a module (milestone 4 design 1.1).
///
/// A declaration with a syntax error after its name is kept with `broken` set and the fields parsed before the error,
/// so that its name is still declared and its uses report nothing more.
///
/// @param name the struct's name
/// @param nameSpan where its name is written
/// @param fields its fields in declaration order
/// @param broken whether its body had a syntax error
/// @param span the whole declaration, from `struct` to its `}`
public record StructDeclaration(
        String name, SourceSpan nameSpan, List<FieldDeclaration> fields, boolean broken, SourceSpan span)
        implements TopLevelItem {

    public StructDeclaration {
        fields = List.copyOf(fields);
    }
}
