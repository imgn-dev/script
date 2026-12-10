package be.imgn.script.internal.java;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/// The classes declared on an engine builder, in declaration order (milestone 3 design 1.2): no class is declared
/// twice, and no two classes share a script name. Not thread-safe.
public final class ClassDeclarations implements ClassLookup {

    private final List<DeclarationOptions> declarations = new ArrayList<>();
    private final Map<Class<?>, DeclaredClass> declaredClasses = new HashMap<>();
    private final Map<String, Class<?>> classesByScriptName = new HashMap<>();

    /// Checks that `type` is not declared yet.
    ///
    /// @throws IllegalArgumentException if it is
    public void requireNotDeclared(Class<?> type) {
        if (declaredClasses.containsKey(type)) {
            throw new IllegalArgumentException("cannot declare " + type.getName() + ": it is declared already");
        }
    }

    /// Checks that no declared class has the script name of `declaredClass`.
    ///
    /// @throws IllegalArgumentException if one has
    public void requireScriptNameAvailable(DeclaredClass declaredClass) {
        var other = classesByScriptName.get(declaredClass.scriptName());
        if (other != null) {
            throw new IllegalArgumentException(
                    "cannot declare " + declaredClass.javaClass().getName() + " as '" + declaredClass.scriptName()
                            + "': " + other.getName() + " is declared under that name");
        }
    }

    /// Returns whether a declared class has the script name `scriptName`.
    public boolean isScriptName(String scriptName) {
        return classesByScriptName.containsKey(scriptName);
    }

    /// Adds a declaration, whose class is not declared yet and whose script name is available.
    public void add(DeclarationOptions options) {
        var declaredClass = options.declaredClass();
        requireNotDeclared(declaredClass.javaClass());
        requireScriptNameAvailable(declaredClass);
        declarations.add(options);
        declaredClasses.put(declaredClass.javaClass(), declaredClass);
        classesByScriptName.put(declaredClass.scriptName(), declaredClass.javaClass());
    }

    /// Returns the declarations, in declaration order.
    public List<DeclarationOptions> declarations() {
        return List.copyOf(declarations);
    }

    @Override
    public Optional<DeclaredClass> declaredClassOf(Class<?> javaClass) {
        return Optional.ofNullable(declaredClasses.get(javaClass));
    }
}
