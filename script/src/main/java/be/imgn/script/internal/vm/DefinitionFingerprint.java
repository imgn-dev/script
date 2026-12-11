package be.imgn.script.internal.vm;

import java.util.List;
import org.jspecify.annotations.Nullable;

/// The interface fingerprint of one definition a module exports (milestone 6 design 6.5): what a module that
/// uses the definition depends on. A module records the fingerprint of each definition of another module it
/// uses, and installing it checks that the installed module still has a definition of that key with an equal
/// fingerprint, so that no change of a signature or of a layout reaches linking, where it would be a raw
/// `WrongMethodTypeException` or, for two fields of the same JVM type swapped, pass silently.
///
/// What the signature holds, by kind: a function, method or operator, its parameter and result types; a
/// variable, its type and whether it is `var`; a constant, its type and its value, each function in it by its
/// identity; a type, its kind and name. The types the signature reaches, at any depth (through fields,
/// variants, `Option`, `Result`, collections and function types, of any module), each have their layout in
/// `types`.
///
/// @param module the name of the module that declares the definition
/// @param key the definition's key in that module's interface: an export's name, or the method name of a method
///     or operator of an exported type (`Damage$scaled`, `Damage$operator$add$0`), which its script call site
///     has
/// @param name how messages name it: `a.apply`, `a.Damage.scaled`, `a.Damage.operator +`, `a.Damage`
/// @param signature the canonical text of its signature, its types written with their module
/// @param types the layout of each struct and sum type of a module its signature reaches, each once, in the
///     order of a breadth-first walk from the signature
public record DefinitionFingerprint(
        String module, String key, String name, String signature, List<TypeFingerprint> types) {

    public DefinitionFingerprint {
        types = List.copyOf(types);
    }

    /// Returns the first difference between this fingerprint, which a unit was compiled against, and
    /// `installed`, the installed module's fingerprint of the same key: the definition's signature, then the
    /// layout of each type it reaches, in order; `null` if they are equal. `unit` is how messages name the
    /// unit: `module` or `snippet`.
    public @Nullable Difference differenceFrom(DefinitionFingerprint installed, String unit) {
        if (!signature.equals(installed.signature)) {
            return new Difference(
                    name,
                    "'" + name + "' changed from '" + signature + "' to '" + installed.signature + "' since the " + unit
                            + " was compiled");
        }
        var count = Math.max(types.size(), installed.types.size());
        for (var index = 0; index < count; index++) {
            var expected = index < types.size() ? types.get(index) : null;
            var actual = index < installed.types.size() ? installed.types.get(index) : null;
            if (expected == null || actual == null || !expected.equals(actual)) {
                return typeDifference(expected, actual, unit);
            }
        }
        return null;
    }

    /// Returns the difference between two layouts at the same place of the walks, which differ: one type for
    /// another, or the first field or variant that differs. A type missing on one side cannot follow equal
    /// layouts, since equal layouts name the same types in the same order; it is reported as the other's
    /// change.
    private static Difference typeDifference(
            @Nullable TypeFingerprint expected, @Nullable TypeFingerprint actual, String unit) {
        if (expected == null || actual == null || !expected.name().equals(actual.name())) {
            var named = expected != null ? expected : actual;
            var typeName = named == null ? "?" : named.name();
            return new Difference(typeName, "type '" + typeName + "' changed since the " + unit + " was compiled");
        }
        var parts = expected.parts();
        var installedParts = actual.parts();
        var count = Math.max(parts.size(), installedParts.size());
        var change = "";
        for (var index = 0; index < count && change.isEmpty(); index++) {
            var before = index < parts.size() ? parts.get(index) : null;
            var after = index < installedParts.size() ? installedParts.get(index) : null;
            change = describeChange(before, after);
        }
        return new Difference(
                expected.name(),
                "type '" + expected.name() + "' changed since the " + unit + " was compiled: " + change);
    }

    /// Returns how a field or variant changed, or an empty text if it did not.
    private static String describeChange(@Nullable String before, @Nullable String after) {
        if (before == null) {
            return "it gained '" + after + "'";
        }
        if (after == null) {
            return "it lost '" + before + "'";
        }
        return before.equals(after) ? "" : "'" + before + "' became '" + after + "'";
    }

    /// The first difference between a recorded fingerprint and the installed one.
    ///
    /// @param name the changed definition or type, as `a.apply` or `a.Damage`
    /// @param message what changed
    public record Difference(String name, String message) {}
}
