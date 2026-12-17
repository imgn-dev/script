package be.imgn.script.docs.examples.events;

import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import be.imgn.script.docs.Fixture;

/// Declares the events of the page: `enemyKilled(kind, xp)`, `player.enteredArea(area)` and `questCompleted(quest)`.
final class GameEvents implements Fixture {

    @Override
    public Engine engine() {
        return declare();
    }

    /// Returns an engine that declares the events of the page.
    static Engine declare() {
        return Engine.builder()
                .declareEvent("enemyKilled", ScriptType.STRING, ScriptType.I32)
                .declareEvent("player.enteredArea", ScriptType.STRING)
                .declareEvent("questCompleted", ScriptType.STRING)
                .build();
    }
}
