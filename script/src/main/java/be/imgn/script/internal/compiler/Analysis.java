package be.imgn.script.internal.compiler;

import be.imgn.script.Diagnostic;
import be.imgn.script.internal.semantics.SymbolRecorder;
import java.util.List;

/// What [Compiler#analyze] found in a module's source for an editor (milestone 9 design 6), or what
/// [ModuleCompilation#analysis()] finds in a compiled one.
///
/// @param parsed the source lexed and parsed: its text, tokens, comments and syntax tree
/// @param diagnostics what compiling it reports, in report order
/// @param symbols the symbols its names resolve to
public record Analysis(ParsedModule parsed, List<Diagnostic> diagnostics, SymbolRecorder symbols) {

    public Analysis {
        diagnostics = List.copyOf(diagnostics);
    }
}
