package be.imgn.script;

import static java.util.Objects.requireNonNull;

import java.util.List;

/// A node of a source's syntax tree ([SourceAnalysis#syntaxTree()]): one per construct of the source, with its kind,
/// its exact span and the nodes of the constructs written in it.
///
/// The kind names the construct as the compiler's syntax tree does: `ModuleSyntax` for the whole source, then
/// `FunctionDeclaration`, `VariableDeclaration`, `IfStatement`, `BinaryExpression`, `MatchArm`, `Named` (a type
/// written with a name), and so on. New syntax appears as new kinds. A source with syntax errors still has a tree:
/// what could not be parsed is an `ErrorExpression` or is missing, and the rest is there.
///
/// @param kind the kind of construct
/// @param location where it is written, from its first to its last character
/// @param children the nodes of the constructs written in it, in source order
/// @since 0.1.0
public record SyntaxNode(String kind, SourceLocation location, List<SyntaxNode> children) {

    /// Creates a node.
    ///
    /// @throws NullPointerException if an argument or a child is `null`
    /// @since 0.1.0
    public SyntaxNode {
        requireNonNull(kind, "kind");
        requireNonNull(location, "location");
        children = List.copyOf(children);
    }
}
