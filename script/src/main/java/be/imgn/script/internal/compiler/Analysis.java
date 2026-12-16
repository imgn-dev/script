package be.imgn.script.internal.compiler;

import be.imgn.script.Diagnostic;
import be.imgn.script.internal.semantics.SymbolRecorder;
import be.imgn.script.internal.syntax.ModuleSyntax;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.SourceText;
import be.imgn.script.internal.syntax.Token;
import java.util.List;

/// What [Compiler#analyze] found in a module's source for an editor (milestone 9 design 6).
///
/// @param source the source text
/// @param tokens its tokens, ending with the end of the file
/// @param comments the spans of its comments, in source order
/// @param syntax its syntax tree
/// @param diagnostics what compiling it reports, in source order
/// @param symbols the symbols its names resolve to
public record Analysis(
        SourceText source,
        List<Token> tokens,
        List<SourceSpan> comments,
        ModuleSyntax syntax,
        List<Diagnostic> diagnostics,
        SymbolRecorder symbols) {

    public Analysis {
        tokens = List.copyOf(tokens);
        comments = List.copyOf(comments);
        diagnostics = List.copyOf(diagnostics);
    }
}
