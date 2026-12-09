package be.imgn.script.internal.vm;

/// A global definition a compiled unit uses, with the signature the compiler saw (design 4.2). Installing the unit
/// checks that each of its dependencies still has that signature.
///
/// @param path the definition's path
/// @param signature its signature when the unit was compiled
public record Dependency(String path, Signature signature) {}
