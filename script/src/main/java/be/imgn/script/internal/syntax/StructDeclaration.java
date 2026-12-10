package be.imgn.script.internal.syntax;

import java.util.List;

/// `struct Name { field: type, ... fn method(self) { ... } ... }` at the top level of a module (milestone 4 design
/// 1.1, 1.5): its fields, then its methods.
///
/// A declaration with a syntax error after its name is kept with `broken` set and the fields parsed before the error,
/// so that its name is still declared and its uses report nothing more.
///
/// @param name the struct's name
/// @param nameSpan where its name is written
/// @param fields its fields in declaration order
/// @param methods its methods in declaration order
/// @param broken whether its body had a syntax error
/// @param span the whole declaration, from `struct` to its `}`
public record StructDeclaration(
        String name,
        SourceSpan nameSpan,
        List<FieldDeclaration> fields,
        List<FunctionDeclaration> methods,
        boolean broken,
        SourceSpan span)
        implements TypeDeclaration {

    public StructDeclaration {
        fields = List.copyOf(fields);
        methods = List.copyOf(methods);
    }

    /// Returns this declaration, broken and with its methods abandoned: what is kept of a struct whose body was
    /// nested too deeply to parse.
    public StructDeclaration abandoned() {
        var abandonedMethods =
                methods.stream().map(FunctionDeclaration::abandoned).toList();
        return new StructDeclaration(name, nameSpan, fields, abandonedMethods, true, span);
    }
}
