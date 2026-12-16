package be.imgn.script.internal.compiler;

import be.imgn.script.SourceLocation;
import be.imgn.script.internal.semantics.BoundModule;
import be.imgn.script.internal.semantics.ConstantSymbol;
import be.imgn.script.internal.semantics.FunctionSymbol;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.ModuleSymbol;
import be.imgn.script.internal.semantics.ModuleVariableSymbol;
import be.imgn.script.internal.semantics.StructSymbol;
import be.imgn.script.internal.semantics.SumTypeSymbol;
import be.imgn.script.internal.semantics.TypeSymbol;
import be.imgn.script.internal.syntax.NameSpans;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.SourceText;
import be.imgn.script.internal.syntax.Token;
import be.imgn.script.internal.vm.ModuleInterface;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/// Where the exported declarations of a module are, which its interface keeps for an editor's go-to-definition from
/// another module (milestone 9 design 6.1): each export by its name, and each member of an exported type by
/// [ModuleInterface#memberKey(String, String)].
final class DeclarationLocations {

    private final SourceText source;
    private final List<Token> tokens;
    private final Map<String, SourceLocation> locations = new HashMap<>();

    private DeclarationLocations(SourceText source, List<Token> tokens) {
        this.source = source;
        this.tokens = tokens;
    }

    /// Returns the locations of the names of the exported declarations of `module`, lexed as `tokens`.
    static Map<String, SourceLocation> of(BoundModule module, List<Token> tokens) {
        var declarations = new DeclarationLocations(module.source(), tokens);
        for (var export : module.exports()) {
            declarations.add(
                    export.name(),
                    switch (export) {
                        case FunctionSymbol function -> function.nameSpan();
                        case TypeSymbol type -> declarations.typeSpan(type);
                        case ConstantSymbol constant ->
                            declarations.nameIn(constant.declarationSpan(), constant.name());
                        case ModuleVariableSymbol variable ->
                            declarations.nameIn(variable.declarationSpan(), variable.name());
                        case LocalVariable local ->
                            throw new IllegalArgumentException("a local is never exported: " + local);
                        case ModuleSymbol imported ->
                            throw new IllegalArgumentException("a module is never exported: " + imported);
                    });
        }
        return declarations.locations;
    }

    /// Adds the members of `type` and returns the span of its name.
    private SourceSpan typeSpan(TypeSymbol type) {
        var typeName = type.name();
        if (type instanceof StructSymbol struct) {
            for (var field : struct.fields()) {
                add(ModuleInterface.memberKey(typeName, field.name()), field.span());
            }
        } else if (type instanceof SumTypeSymbol sum) {
            for (var variant : sum.variants()) {
                var variantKey = ModuleInterface.memberKey(typeName, variant.name());
                add(variantKey, variant.span());
                for (var field : variant.fields()) {
                    add(ModuleInterface.memberKey(variantKey, field.name()), field.span());
                }
            }
        }
        for (var method : type.methods()) {
            add(ModuleInterface.memberKey(typeName, method.name()), method.nameSpan());
        }
        for (var operator : type.operators()) {
            var function = operator.function();
            add(ModuleInterface.memberKey(typeName, function.name()), function.nameSpan());
        }
        return type.span();
    }

    private SourceSpan nameIn(SourceSpan declaration, String name) {
        return NameSpans.firstIn(tokens, declaration, name);
    }

    private void add(String key, SourceSpan span) {
        locations.put(key, source.locationOf(span));
    }
}
