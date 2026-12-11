package be.imgn.script.internal.semantics;

import be.imgn.script.internal.patterns.PatternResults;
import be.imgn.script.internal.syntax.SourceText;
import be.imgn.script.internal.vm.DefinitionFingerprint;
import be.imgn.script.internal.vm.Dependency;
import be.imgn.script.internal.vm.ModuleInterface;
import java.util.List;

/// The bound tree of one module, ready for code generation.
///
/// @param moduleName the module's name, which also names its generated class
/// @param source the source text, for line numbers and the class's `SourceFile` attribute
/// @param types the types the module declares, in declaration order (milestone 4 design 7.1)
/// @param functions the module's functions, in source order; after lowering, also a function per lambda
/// @param lambdas the lambdas written in the module, in source order (milestone 6 design 1.2); after lowering,
///     none: each is one of `functions`
/// @param statements the top-level statements, which form the module initialiser
/// @param exports the symbols of the module's exported functions, types, constants and module variables, in
///     source order (milestone 6 design 6.1)
/// @param dependencies the global definitions the module uses, in the order of their first use (design 4.2)
/// @param imports the interfaces of the modules it imports, in the order of the imports: those it is compiled
///     against
/// @param interfaceUses the fingerprint of each export of another module it names, in the order of first use
///     (milestone 6 design 6.5)
/// @param publications what it publishes into the global scope, and the publications of other modules it uses
///     (milestone 6 design 7.2)
/// @param patterns the results of the analysis of its `match`es and `if let`s (milestone 4 design 4.6)
public record BoundModule(
        String moduleName,
        SourceText source,
        List<Type> types,
        List<BoundFunction> functions,
        List<LambdaSymbol> lambdas,
        List<BoundStatement> statements,
        List<Symbol> exports,
        List<Dependency> dependencies,
        List<ModuleInterface> imports,
        List<DefinitionFingerprint> interfaceUses,
        ModulePublications publications,
        PatternResults patterns) {

    public BoundModule {
        types = List.copyOf(types);
        functions = List.copyOf(functions);
        lambdas = List.copyOf(lambdas);
        statements = List.copyOf(statements);
        exports = List.copyOf(exports);
        dependencies = List.copyOf(dependencies);
        imports = List.copyOf(imports);
        interfaceUses = List.copyOf(interfaceUses);
    }
}
