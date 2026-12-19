package be.imgn.script;

import be.imgn.script.internal.compiler.Analysis;
import be.imgn.script.internal.compiler.DiagnosticOrder;
import be.imgn.script.internal.semantics.SymbolRecorder;
import be.imgn.script.internal.syntax.SourceText;
import be.imgn.script.internal.syntax.SourceTokens;
import be.imgn.script.internal.syntax.SyntaxTrees;
import java.util.List;
import java.util.Optional;

/// What an editor needs to know about a module's source, from [Engine#analyze(Source, VmDefinitions)]: its tokens,
/// its syntax tree, its diagnostics, and what each name refers to. Syntax highlighting, error squiggles, hover,
/// go-to-definition and completion are built on it.
///
/// An analysis is computed whole when it is created and never changes: it may be shared between threads. A source
/// with errors is analysed as far as it can be: its tokens, its tree and the symbols of the names the compiler could
/// resolve are there, with the diagnostics of what it could not.
///
/// Lines and columns are 1-based, columns counted in UTF-16 code units, as in [SourceLocation]. A position is
/// inside a name from the name's first character up to, but not including, the character after its last one.
///
/// @since 0.1.0
public final class SourceAnalysis {

    private final Source source;
    private final SourceText text;
    private final List<SourceToken> tokens;
    private final SyntaxNode syntaxTree;
    private final List<Diagnostic> diagnostics;
    private final SymbolRecorder symbols;

    SourceAnalysis(Source source, Analysis analysis) {
        var parsed = analysis.parsed();
        this.source = source;
        this.text = parsed.text();
        this.tokens = SourceTokens.of(text, parsed.tokens(), parsed.comments());
        this.syntaxTree = SyntaxTrees.of(parsed.syntax());
        this.diagnostics = DiagnosticOrder.sorted(analysis.diagnostics());
        this.symbols = analysis.symbols();
    }

    /// Returns the source that was analysed.
    ///
    /// @return the source
    /// @since 0.1.0
    public Source source() {
        return source;
    }

    /// Returns the tokens of the source, comments included, in source order. They do not overlap; the text between
    /// them is whitespace. Text that is no token is a [SourceToken.Kind#BAD] token.
    ///
    /// @return the tokens
    /// @since 0.1.0
    public List<SourceToken> tokens() {
        return tokens;
    }

    /// Returns the syntax tree of the source, whose root, of kind [SyntaxNode.Kind#MODULE], spans the whole source.
    /// The tree is stable API: its kinds, roles and attributes are documented by [SyntaxNode].
    ///
    /// @return the root of the tree
    /// @since 0.1.0
    public SyntaxNode syntaxTree() {
        return syntaxTree;
    }

    /// Returns the errors and the warnings of the source, those [Engine#compile(Source, VmDefinitions)] reports, in
    /// source order: by start, then in the order they were reported.
    ///
    /// @return the diagnostics, empty if there are none
    /// @since 0.1.0
    public List<Diagnostic> diagnostics() {
        return diagnostics;
    }

    /// Returns the symbol of the name at `line` and `column`: what the name refers to, or what it declares.
    ///
    /// @param line the 1-based line
    /// @param column the 1-based column, in UTF-16 code units
    /// @return the symbol, or empty if no name is there, or if what it names could not be resolved, or if the
    ///     source has no such position
    /// @throws IllegalArgumentException if `line` or `column` is less than 1
    /// @since 0.1.0
    public Optional<SymbolInfo> symbolAt(int line, int column) {
        var offset = offsetOf(line, column);
        return offset < 0 ? Optional.empty() : Optional.ofNullable(symbols.symbolAt(offset));
    }

    /// Returns what completes the name being written at `line` and `column`, where a cursor is: the name that ends
    /// there or that the position is in, or a new one. Each completion's [SymbolInfo#reference()] is the span of
    /// that name, which the completion replaces, empty at the position for a new name.
    ///
    /// After `receiver.`, they are the members of the receiver: a value's fields, methods and properties, a sum
    /// type's variants, a module's exports, a namespace's definitions, a Java class's static members, or a built-in
    /// type's or namespace's constants and functions. A source that stops at the `.` does not parse as a member
    /// access: to complete `receiver.`, analyse the source with a placeholder name after the `.`, and ask at the
    /// end of it. Anywhere else, they are the names visible there: the locals declared before it around it, the
    /// module's own declarations and imports, the global definitions and namespaces, and the predeclared names, a
    /// name hiding those of the same name in that order. The list is not filtered by what the name being written
    /// starts with.
    ///
    /// @param line the 1-based line
    /// @param column the 1-based column, in UTF-16 code units
    /// @return the completions, empty if there are none or if the source has no such position
    /// @throws IllegalArgumentException if `line` or `column` is less than 1
    /// @since 0.1.0
    public List<SymbolInfo> completionsAt(int line, int column) {
        var offset = offsetOf(line, column);
        return offset < 0 ? List.of() : symbols.completionsAt(offset, syntaxTree);
    }

    private int offsetOf(int line, int column) {
        if (line < 1) {
            throw new IllegalArgumentException("line must be at least 1: " + line);
        }
        if (column < 1) {
            throw new IllegalArgumentException("column must be at least 1: " + column);
        }
        return text.offsetOf(line, column);
    }
}
