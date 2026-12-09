package be.imgn.script.internal.java;

/// A Java class declared on an engine, under the name scripts use for it (milestone 3 design 1.1). Created by the
/// engine builder's `declareClass` and compared by value, so that the signatures and types that mention it
/// compare by value too (milestone 3 plan, amendment 19).
///
/// @param javaClass the declared class
/// @param scriptName the name scripts use for it, an identifier
public record DeclaredClass(Class<?> javaClass, String scriptName) {}
