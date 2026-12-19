package be.imgn.script.docs.examples.javaclasses;

import be.imgn.script.Engine;
import be.imgn.script.docs.Fixture;

/// Declares the bestiary's monsters on an engine that shows scripts only the members the game exposes.
final class GuardedBestiary implements Fixture {

    @Override
    public Engine engine() {
        return declare();
    }

    /// Returns the engine of the page's section on exposed members.
    static Engine declare() {
        return Engine.builder()
                .exposedMembersOnly(true)
                .declareClass(Entity.class, entity -> entity.expose("name"))
                .declareClass(Monster.class, monster -> monster.expose("new", "name", "hit"))
                .declareEnum(Element.class)
                .build();
    }
}
