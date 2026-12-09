package be.imgn.script.internal.syntax;

/// The syntax tree of a snippet (milestone 2 design 6.1): the contents of a block, statements then an optional
/// trailing expression, up to the end of the text.
///
/// @param source the source text
/// @param body the snippet's statements and trailing expression; its span runs from the first token's start to the
///     last token's end, and is empty at offset 0 for a snippet without tokens
public record SnippetSyntax(SourceText source, Block body) {}
