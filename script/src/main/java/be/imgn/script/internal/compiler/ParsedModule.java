package be.imgn.script.internal.compiler;

import be.imgn.script.Source;
import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.syntax.Lexer;
import be.imgn.script.internal.syntax.ModuleSyntax;
import be.imgn.script.internal.syntax.Parser;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.SourceText;
import be.imgn.script.internal.syntax.Token;
import java.util.ArrayList;
import java.util.List;

/// A module's source lexed and parsed, once, with the problems found so far: what compiling it starts from, and
/// what its analysis reads (design 3.8).
///
/// @param tokens its tokens, ending with the end of the file
/// @param comments the spans of its comments, in source order
/// @param syntax its syntax tree, which holds its text
/// @param diagnostics where its problems are reported
public record ParsedModule(
        List<Token> tokens, List<SourceSpan> comments, ModuleSyntax syntax, DiagnosticBag diagnostics) {

    public ParsedModule {
        tokens = List.copyOf(tokens);
        comments = List.copyOf(comments);
    }

    /// Lexes and parses `source`, keeping the spans of its comments.
    public static ParsedModule parse(Source source) {
        var text = new SourceText(source.name(), source.text());
        var diagnostics = new DiagnosticBag(text);
        var comments = new ArrayList<SourceSpan>();
        var tokens = Lexer.tokenizeKeepingComments(text, diagnostics, comments);
        return new ParsedModule(tokens, comments, Parser.parse(text, tokens, diagnostics), diagnostics);
    }

    /// Returns the text of the source.
    public SourceText text() {
        return syntax.source();
    }
}
