package be.imgn.script.internal.vm;

import be.imgn.script.SourceLocation;
import be.imgn.script.internal.layout.LayoutDescription;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.semantics.ConstantSymbol;
import be.imgn.script.internal.semantics.FunctionSymbol;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.ModuleSymbol;
import be.imgn.script.internal.semantics.ModuleVariableSymbol;
import be.imgn.script.internal.semantics.Symbol;
import be.imgn.script.internal.semantics.TypeSymbol;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SequencedMap;
import org.jspecify.annotations.Nullable;

/// The interface of a module (milestone 6 design 6.4, 6.5, 10.3): what it exports, with the signatures, layouts
/// and constant values its importers compile against, and the interface fingerprint of each exported definition
/// and of each method and operator of its exported types, which installing an importer compares with those it
/// recorded. A compiled module carries its interface, and a VM's definitions hold the interface of each module
/// installed in it from the moment its initialiser returns, never for an installation that failed.
///
/// @param moduleName the module's name
/// @param exports its exports, in source order
/// @param fingerprints the fingerprint of each exported definition, by key ([DefinitionFingerprint#key()]): the
///     exports in source order, each type followed by its methods and operators
/// @param publications the fingerprint of each export the module also publishes into the global scope with
///     `export global` (milestone 6 design 7.2), by its path, which is the export's name, in source order: what
///     a module that uses the path depends on, written with the path, so that a function's fingerprint is the
///     same whichever module owns the path
/// @param imports the modules it imports, in source order: what a reload checks for an import cycle through an
///     installed module (milestone 7 design HR1)
/// @param sourceName the name of the source it was compiled from
/// @param locations where each exported definition is declared, by name, and each field, variant, method and
///     operator definition of an exported type, by [#memberKey(String, String)] (a variant's field by the key of
///     the variant, then `.` and the field's name): what an editor goes to from a use in another module (milestone
///     9 design 6.1). They are no part of a fingerprint, so moving a declaration changes no importer's.
public record ModuleInterface(
        String moduleName,
        List<ModuleExport> exports,
        SequencedMap<String, DefinitionFingerprint> fingerprints,
        SequencedMap<String, DefinitionFingerprint> publications,
        List<String> imports,
        String sourceName,
        Map<String, SourceLocation> locations) {

    public ModuleInterface {
        exports = List.copyOf(exports);
        imports = List.copyOf(imports);
        fingerprints = Collections.unmodifiableSequencedMap(new LinkedHashMap<>(fingerprints));
        publications = Collections.unmodifiableSequencedMap(new LinkedHashMap<>(publications));
        locations = Map.copyOf(locations);
    }

    /// Returns the interface of the module `moduleName` whose exported declarations have the symbols `exports`,
    /// in source order, as the checker gives them: functions, types, constants and module variables; whose
    /// definitions have the fingerprints `fingerprints`; and whose publications have the fingerprints
    /// `publications`, by path; which imports the modules `imports`; and whose source is named `sourceName`, its
    /// declarations at `locations`.
    public static ModuleInterface of(
            String moduleName,
            List<Symbol> exports,
            Map<String, DefinitionFingerprint> fingerprints,
            Map<String, DefinitionFingerprint> publications,
            List<String> imports,
            String sourceName,
            Map<String, SourceLocation> locations) {
        var layouts = new Layouts();
        var moduleExports = new ArrayList<ModuleExport>();
        for (var symbol : exports) {
            moduleExports.add(exportOf(symbol, layouts));
        }
        return new ModuleInterface(
                moduleName,
                moduleExports,
                new LinkedHashMap<>(fingerprints),
                new LinkedHashMap<>(publications),
                imports,
                sourceName,
                locations);
    }

    /// Returns the key of the member `member` of the type `typeName` in [#locations()]: `Damage.amount`,
    /// `Outcome.Hit`.
    public static String memberKey(String typeName, String member) {
        return typeName + "." + member;
    }

    /// Returns where the definition `key` of [#locations()] is declared, or `null` if the interface locates none.
    public @Nullable SourceLocation location(String key) {
        return locations.get(key);
    }

    /// Returns the fingerprint of the publication at `path`, or `null` if the module publishes nothing there.
    public @Nullable DefinitionFingerprint publication(String path) {
        return publications.get(path);
    }

    /// Returns the signature of the global definition the module publishes at `path` (milestone 6 design 7.2):
    /// a function's parameter and return types, or the export of a type, a constant or a variable.
    ///
    /// @throws IllegalArgumentException if the module publishes nothing at `path`
    public Signature publishedSignature(String path) {
        var export = publications.containsKey(path) ? export(path) : null;
        if (export == null) {
            throw new IllegalArgumentException("module '" + moduleName + "' publishes no '" + path + "'");
        }
        if (export instanceof ModuleExport.FunctionExport(var function)) {
            return new Signature.ScriptFunctionSignature(function.parameterTypes(), function.returnType());
        }
        return new Signature.PublishedSignature(export);
    }

    /// Returns the export named `name`, or `null` if the module exports nothing of that name.
    public @Nullable ModuleExport export(String name) {
        for (var export : exports) {
            if (export.name().equals(name)) {
                return export;
            }
        }
        return null;
    }

    /// Returns the fingerprint of the exported definition whose key is `key`, or `null` if there is none.
    public @Nullable DefinitionFingerprint fingerprint(String key) {
        return fingerprints.get(key);
    }

    private static ModuleExport exportOf(Symbol symbol, Layouts layouts) {
        return switch (symbol) {
            case FunctionSymbol function -> new ModuleExport.FunctionExport(function);
            case TypeSymbol type -> new ModuleExport.TypeExport(type, LayoutDescription.of(type.type(), layouts));
            case ConstantSymbol constant ->
                new ModuleExport.ConstantExport(constant.name(), constant.type(), constant.value());
            case ModuleVariableSymbol variable ->
                new ModuleExport.VariableExport(variable.name(), variable.type(), variable.mutable());
            case LocalVariable local ->
                throw new IllegalArgumentException("a local is never exported: " + local.name());
            case ModuleSymbol module ->
                throw new IllegalArgumentException("an imported module is never exported: " + module.name());
        };
    }
}
