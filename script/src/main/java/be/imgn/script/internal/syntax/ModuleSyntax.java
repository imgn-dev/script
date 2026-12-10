package be.imgn.script.internal.syntax;

import java.util.List;

/// The syntax tree of one module: its functions, types and top-level statements in source order, and the source they
/// come from.
///
/// @param source the source text
/// @param items the functions, struct declarations and top-level statements
public record ModuleSyntax(SourceText source, List<TopLevelItem> items) {

    public ModuleSyntax {
        items = List.copyOf(items);
    }
}
