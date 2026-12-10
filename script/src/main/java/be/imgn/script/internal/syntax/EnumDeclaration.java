package be.imgn.script.internal.syntax;

import java.util.List;

/// `enum Name { Variant, Variant { field: type }, Variant(type), ... fn method(self) { ... } ... }` at the top level of
/// a module (milestone 4 design 2.1): its variants, then its methods.
///
/// A declaration with a syntax error after its name is kept with `broken` set and the variants parsed before the
/// error, so that its name is still declared and its uses report nothing more.
///
/// @param name the sum type's name
/// @param nameSpan where its name is written
/// @param variants its variants in declaration order
/// @param methods its methods in declaration order
/// @param broken whether its body had a syntax error
/// @param span the whole declaration, from `enum` to its `}`
public record EnumDeclaration(
        String name,
        SourceSpan nameSpan,
        List<VariantDeclaration> variants,
        List<FunctionDeclaration> methods,
        boolean broken,
        SourceSpan span)
        implements TypeDeclaration {

    public EnumDeclaration {
        variants = List.copyOf(variants);
        methods = List.copyOf(methods);
    }

    /// Returns this declaration, broken and with its methods abandoned: what is kept of a sum type whose body was
    /// nested too deeply to parse.
    public EnumDeclaration abandoned() {
        var abandonedMethods =
                methods.stream().map(FunctionDeclaration::abandoned).toList();
        return new EnumDeclaration(name, nameSpan, variants, abandonedMethods, true, span);
    }
}
