package be.imgn.script.internal.vm;

import java.util.List;

/// The layout of a struct or sum type of a module as an interface fingerprint records it (milestone 6 design
/// 6.5): what an importer's code depends on of the type, whether or not it names it. A struct's fields in
/// order, each with its type and its default, which importers fold into their constructions; a sum type's
/// variants in order, each as it is declared, which tells its form and its fields. Types are written with their
/// module (`a.Damage`), so that a field of a same-named type of another module differs.
///
/// @param name the type's name with its module, as `a.Damage`
/// @param parts one text per field of a struct (`field amount: i32 = 3`) or per variant of a sum type
///     (`variant Hit { amount: i32 }`, `variant Heal(i32)`, `variant Miss`), in declaration order
public record TypeFingerprint(String name, List<String> parts) {

    public TypeFingerprint {
        parts = List.copyOf(parts);
    }
}
