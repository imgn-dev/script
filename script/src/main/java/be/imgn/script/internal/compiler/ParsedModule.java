package be.imgn.script.internal.compiler;

import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.syntax.ModuleSyntax;
import be.imgn.script.internal.syntax.Token;
import java.util.List;

/// A module's source lexed and parsed, with the problems found so far.
///
/// @param tokens its tokens
/// @param syntax its syntax tree
/// @param diagnostics where its problems are reported
record ParsedModule(List<Token> tokens, ModuleSyntax syntax, DiagnosticBag diagnostics) {}
