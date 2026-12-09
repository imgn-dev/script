package be.imgn.script.internal.semantics;

import be.imgn.script.internal.java.DeclaredClass;

/// The type of a non-null reference to an object of a Java class declared on the engine (milestone 3 design 3.1),
/// written with the class's script name: `Monster`.
///
/// @param declaredClass the declared class
public record JavaClassType(DeclaredClass declaredClass) implements Type {

    @Override
    public String displayName() {
        return declaredClass.scriptName();
    }
}
