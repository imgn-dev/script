package game;

import be.imgn.script.Engine;
import game.world.Hero;

/// The host's engine, which declares [Hero] to scripts.
final class Scripts {

    private Scripts() {}

    static Engine engine() {
        return Engine.builder().declareClass(Hero.class).build();
    }
}
