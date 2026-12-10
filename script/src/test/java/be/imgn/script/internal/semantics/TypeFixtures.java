package be.imgn.script.internal.semantics;

import be.imgn.script.internal.java.DeclarationOptions;
import be.imgn.script.internal.java.DeclaredClass;
import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.vm.EngineDefinitions;
import be.imgn.script.internal.vm.GlobalScope;
import be.imgn.script.internal.vm.GlobalState;
import java.util.Arrays;

/// Java classes for the tests of the types of Java values (milestone 3 design 2.2, 2.4, 3): a small hierarchy of
/// declared classes with an undeclared common superclass, and undeclared classes seen as opaque types. The tests
/// build the declared classes and the types directly, without an engine.
public final class TypeFixtures {

    public static final DeclaredClass NAMED = new DeclaredClass(Named.class, "Named");
    public static final DeclaredClass ENTITY = new DeclaredClass(Entity.class, "Entity");
    public static final DeclaredClass HERO = new DeclaredClass(Hero.class, "Hero");
    public static final DeclaredClass VILLAIN = new DeclaredClass(Villain.class, "Villain");
    public static final DeclaredClass SIBLING = new DeclaredClass(Sibling.class, "Sibling");
    public static final DeclaredClass COMPASS = new DeclaredClass(Compass.class, "Compass");

    public static final JavaClassType NAMED_TYPE = new JavaClassType(NAMED);
    public static final JavaClassType ENTITY_TYPE = new JavaClassType(ENTITY);
    public static final JavaClassType HERO_TYPE = new JavaClassType(HERO);
    public static final JavaClassType VILLAIN_TYPE = new JavaClassType(VILLAIN);
    public static final JavaClassType SIBLING_TYPE = new JavaClassType(SIBLING);

    public static final OpaqueType OBJECT_TYPE = new OpaqueType(Object.class);
    public static final OpaqueType BASE_TYPE = new OpaqueType(Base.class);
    public static final OpaqueType HANDLE_TYPE = new OpaqueType(Handle.class);
    public static final OpaqueType SPECIAL_HANDLE_TYPE = new OpaqueType(SpecialHandle.class);
    public static final OpaqueType CHAR_SEQUENCE_TYPE = new OpaqueType(CharSequence.class);
    public static final OpaqueType HERO_ARRAY_TYPE = new OpaqueType(Hero[].class);

    private TypeFixtures() {}

    /// Returns the definitions of an engine that declares `declaredClasses`, each under its script name, with their
    /// class table: what a VM of such an engine compiles against. The table is built directly, without the checks
    /// of `Engine.Builder.declareClass`, whose export check would fail when Surefire runs only tests of another
    /// package, since it opens only the packages of the tests it runs.
    public static GlobalScope scopeDeclaring(DeclaredClass... declaredClasses) {
        var declarations = Arrays.stream(declaredClasses)
                .map(declaredClass -> {
                    var options = new DeclarationOptions.Builder(declaredClass.javaClass());
                    options.name(declaredClass.scriptName());
                    return options.build();
                })
                .toList();
        var definitions = new EngineDefinitions.Builder();
        Arrays.stream(declaredClasses).forEach(definitions::declareClass);
        return new GlobalState(definitions.build(JavaClasses.of(declarations))).scope();
    }

    /// A declared interface, implemented by [Entity].
    public interface Named {}

    /// An undeclared superclass of the declared classes.
    public static class Base {

        /// A static field of the undeclared class, which the declared subclasses inherit but do not make visible.
        public static final String MOTTO = "base";
    }

    /// A declared class with an undeclared superclass.
    public static class Entity extends Base implements Named {}

    /// A declared subclass of [Entity].
    public static class Hero extends Entity {}

    /// Another declared subclass of [Entity].
    public static class Villain extends Entity {}

    /// A declared class whose only common superclass with [Entity] is the undeclared [Base].
    public static class Sibling extends Base {}

    /// A declared enum, with a static field of its own type that is not one of its constants.
    public enum Compass {
        NORTH,
        SOUTH;

        /// The default direction: a constant of the class, not of the enum.
        public static final Compass DEFAULT = NORTH;
    }

    /// An undeclared class without a declared supertype: its values are opaque.
    public static class Handle {}

    /// An undeclared subclass of [Handle].
    public static class SpecialHandle extends Handle {}
}
