package be.imgn.script.internal.syntax;

import java.util.List;

/// `struct Name { field: type, ... fn method(self) { ... } operator +(...) -> T { ... } ... }` at the top level of a
/// module (milestone 4 design 1.1, 1.5, 5): its fields, then its methods and operator definitions.
///
/// A declaration with a syntax error after its name is kept with `broken` set and the fields parsed before the error,
/// so that its name is still declared and its uses report nothing more.
///
/// @param exported whether `export` precedes it (milestone 6 design 6.1)
/// @param published whether `export global` precedes it, which publishes it into the global scope (milestone 6
///     design 7.2); a published type is exported too
/// @param name the struct's name
/// @param nameSpan where its name is written
/// @param fields its fields in declaration order
/// @param methods its methods in declaration order
/// @param operators its operator definitions in declaration order
/// @param broken whether its body had a syntax error
/// @param span the whole declaration, from `export` or `struct` to its `}`
public record StructDeclaration(
        boolean exported,
        boolean published,
        String name,
        SourceSpan nameSpan,
        List<FieldDeclaration> fields,
        List<FunctionDeclaration> methods,
        List<OperatorDeclaration> operators,
        boolean broken,
        SourceSpan span)
        implements TypeDeclaration {

    public StructDeclaration {
        fields = List.copyOf(fields);
        methods = List.copyOf(methods);
        operators = List.copyOf(operators);
    }

    /// Returns this declaration, broken and with its methods and operators abandoned: what is kept of a struct whose
    /// body was nested too deeply to parse.
    public StructDeclaration abandoned() {
        var abandonedMethods =
                methods.stream().map(FunctionDeclaration::abandoned).toList();
        var abandonedOperators =
                operators.stream().map(OperatorDeclaration::abandoned).toList();
        return new StructDeclaration(
                exported, published, name, nameSpan, fields, abandonedMethods, abandonedOperators, true, span);
    }
}
