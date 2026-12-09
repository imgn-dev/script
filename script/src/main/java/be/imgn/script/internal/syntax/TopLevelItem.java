package be.imgn.script.internal.syntax;

/// An item of a module's body (design 1): a function declaration, or a statement of the module initialiser.
public sealed interface TopLevelItem permits Statement, FunctionDeclaration {

    SourceSpan span();
}
