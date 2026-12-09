package be.imgn.script.internal.vm;

import be.imgn.script.internal.semantics.ExpectedResult;

/// What identifies a snippet in the snippet caches (milestone 2 design 6.5): its text and the result expected of it.
/// No stated type is a key of its own, distinct from every type.
///
/// @param text the snippet's text
/// @param expected the result the host expects
public record SnippetKey(String text, ExpectedResult expected) {}
