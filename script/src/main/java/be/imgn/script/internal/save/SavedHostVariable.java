package be.imgn.script.internal.save;

/// A writable host variable of a save's `HOST` section (milestone 7 design 4.4, 3.1).
///
/// @param path its path
/// @param type the index of its type
/// @param saved whether its value is saved (a script-value type); otherwise it is a binding, which the host makes
public record SavedHostVariable(String path, int type, boolean saved) {}
