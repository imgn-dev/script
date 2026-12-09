package be.imgn.script.internal.java;

import java.util.Optional;

/// Finds the declaration of a Java class: on an engine ([JavaClasses]), or on an engine builder so far
/// ([ClassDeclarations]), where a host function may use the classes declared before it (milestone 3 design 1.3).
public interface ClassLookup {

    /// Returns the declaration of `javaClass`, if it is declared.
    Optional<DeclaredClass> declaredClassOf(Class<?> javaClass);
}
