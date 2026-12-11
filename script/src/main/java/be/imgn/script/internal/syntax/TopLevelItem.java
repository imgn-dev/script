package be.imgn.script.internal.syntax;

/// An item of a module's body (design 1): an import (milestone 6 design 6.2), a function or type declaration,
/// an event handler (milestone 6 design 9.2), or a statement of the module initialiser.
public sealed interface TopLevelItem
        permits Statement, FunctionDeclaration, TypeDeclaration, ImportDeclaration, EventHandler {

    SourceSpan span();
}
