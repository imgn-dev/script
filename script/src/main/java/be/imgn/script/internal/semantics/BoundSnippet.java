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
/// @param resultType the type of its result; the unit type without a value. Once lowered, a struct result's is
///     the type of the record object the snippet returns
/// @param resultRecord the record class the host receives a struct result as (milestone 4 design 8.3); `null`
///     for any other result
/// @param functions once lowered, the methods of its direct lambdas (milestone 6 design 2.2); none before
/// @param lambdas before lowering, its lambdas, in source order, each direct (milestone 6 design 6.8); none
///     once lowered
/// @param dependencies the global definitions it uses, in the order of their first use (design 4.2)
/// @param patterns the results of the analysis of its `match`es and `if let`s (milestone 4 design 4.6)
/// @param consoleResult the hidden module variable [#CONSOLE_RESULT] of a console snippet with a value, which its
///     body ends by assigning (milestone 9 design 5.2); `null` for any other snippet, and for a console snippet
///     without a value
public record BoundSnippet(
        SourceText source,
        BoundBlock body,
        Type resultType,
        @Nullable Class<? extends Record> resultRecord,
        List<BoundFunction> functions,
        List<LambdaSymbol> lambdas,
        List<Dependency> dependencies,
        PatternResults patterns,
        @Nullable ModuleVariableSymbol consoleResult) {

    /// The name of the hidden module variable of a console snippet's unit that holds its value (milestone 9 design
    /// 5.2), and the prefix of the names of its scalars' cells: no script can name it, since `$` starts no
    /// identifier.
    public static final String CONSOLE_RESULT = "$result";

    public BoundSnippet {
        functions = List.copyOf(functions);
        lambdas = List.copyOf(lambdas);
        dependencies = List.copyOf(dependencies);
    }

    /// Returns whether `cellName`, the name of a module variable or of a scalar of one, names the console result or
    /// one of its scalars (`$result$x`).
    public static boolean isConsoleResultCell(String cellName) {
        return cellName.equals(CONSOLE_RESULT) || cellName.startsWith(CONSOLE_RESULT + "$");
    }
}
