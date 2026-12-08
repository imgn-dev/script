package be.imgn.script.internal.syntax;

import java.util.List;

/// The syntax tree of one module: its statements in source order, and the source they come from.
///
/// @param source the source text
/// @param statements the top-level statements
public record ModuleSyntax(SourceText source, List<Statement> statements) {

    public ModuleSyntax {
        statements = List.copyOf(statements);
    }
}
