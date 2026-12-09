package be.imgn.script.internal.semantics;

import be.imgn.script.internal.syntax.SourceText;
import be.imgn.script.internal.vm.Dependency;
import java.util.List;

/// The bound tree of one module, ready for code generation.
///
/// @param moduleName the module's name, which also names its generated class
/// @param source the source text, for line numbers and the class's `SourceFile` attribute
/// @param functions the module's functions, in source order
/// @param statements the top-level statements, which form the module initialiser
/// @param dependencies the global definitions the module uses, in the order of their first use (design 4.2)
public record BoundModule(
        String moduleName,
        SourceText source,
        List<BoundFunction> functions,
        List<BoundStatement> statements,
        List<Dependency> dependencies) {

    public BoundModule {
        functions = List.copyOf(functions);
        statements = List.copyOf(statements);
        dependencies = List.copyOf(dependencies);
    }
}
