package be.imgn.script.testsuite.fixtures;

/// A typed key, which the test engines do **not** declare: scripts see a key as an opaque value, and the members of
/// [Escapes] that tie a key's type argument to another parameter are not visible.
///
/// @param <T> the type of the values the key stands for
/// @param name the key's name
/// @param defaultValue the value the key stands for when nothing is stored under it
public record Key<T>(String name, T defaultValue) {}
