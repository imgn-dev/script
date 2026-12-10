package be.imgn.script.internal.semantics;

import be.imgn.script.internal.patterns.PatternResults;
import be.imgn.script.internal.syntax.SourceText;
import be.imgn.script.internal.vm.Dependency;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// The bound tree of a snippet, ready for code generation (milestone 2 design 6).
///
/// @param source the snippet's text, for line numbers and the class's `SourceFile` attribute
/// @param body its statements, with its result as the block's value; a snippet without a value has none
/// @param resultType the type of its result; the unit type without a value. Once lowered, a struct result's is the
///     type of the record object the snippet returns
/// @param resultRecord the record class the host receives a struct result as (milestone 4 design 8.3); `null` for
///     any other result
/// @param dependencies the global definitions it uses, in the order of their first use (design 4.2)
/// @param patterns the results of the analysis of its `match`es and `if let`s (milestone 4 design 4.6)
public record BoundSnippet(
        SourceText source,
        BoundBlock body,
        Type resultType,
        @Nullable Class<? extends Record> resultRecord,
        List<Dependency> dependencies,
        PatternResults patterns) {

    public BoundSnippet {
        dependencies = List.copyOf(dependencies);
    }
}
