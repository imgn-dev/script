package be.imgn.script.testsuite.fixtures;

import be.imgn.script.testsuite.ScriptField;

/// A declared class whose superclass, [BaseObject], is not declared.
public class Entity extends BaseObject {

    /// The entity's health, which [#hit(int)] lowers.
    @ScriptField
    public int health = 10;

    private final String name;

    /// Creates an entity named `name`.
    public Entity(String name) {
        this.name = name;
    }

    /// Returns a new entity named `name`; a static method that only this class declares.
    public static Entity named(String name) {
        return new Entity(name);
    }

    /// Returns the kind of `base`, an object of the undeclared class [BaseObject].
    public static String kindOf(BaseObject base) {
        return base.kind();
    }

    /// Returns the tag of `tagged`, an object of the undeclared interface [Tagged].
    public static String tagOf(Tagged tagged) {
        return tagged.tag();
    }

    /// Returns the entity's name.
    public String name() {
        return name;
    }

    @Override
    public String tag() {
        return "entity";
    }

    /// Returns a new entity of the same name; [Hero] overrides it with a more specific result.
    public Entity copy() {
        return new Entity(name);
    }

    /// Lowers the entity's health by `damage`.
    public void hit(int damage) {
        health -= damage;
    }

    /// Returns this entity as its undeclared superclass, which scripts see as an opaque type.
    public BaseObject asBase() {
        return this;
    }

    /// Returns a sidekick named after this entity, of a class scripts cannot access, which they see as `Entity`.
    public Sidekick sidekick() {
        return new Sidekick(name + "'s sidekick");
    }
}
