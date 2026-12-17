package be.imgn.script.docs.examples.hostevents;

import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import be.imgn.script.Vm;
import java.util.ArrayList;
import java.util.List;

/// The host of the page: it declares the events, raises them, and decides what a handler's trap means.
final class Combat {

    private final List<String> faults = new ArrayList<>();
    private final Vm vm;
    private final HitEvent hitEvent;

    Combat(Vm vm) {
        this.vm = vm;
        hitEvent = vm.event("combat.hit", HitEvent.class);
    }

    /// Returns an engine that declares the events of the page.
    static Engine engine() {
        return Engine.builder()
                .declareClass(Hit.class)
                .declareEvent("combat.hit", ScriptType.of(Hit.class))
                .declareEvent("quest.completed", ScriptType.STRING, ScriptType.I32)
                .build();
    }

    /// Lets the scripts soften a blow, and returns the damage left.
    int strike(String target, int damage) {
        var hit = new Hit(target, damage);
        hitEvent.raise(hit);
        return hit.damage();
    }

    /// Tells the scripts that a quest is done.
    void complete(String quest, int reward) {
        vm.raise("quest.completed", quest, reward);
    }

    /// Logs each handler's trap and goes on with the next handler; disables a module at its third fault.
    void forgiveTraps() {
        vm.setEventTrapListener((event, trap) -> {
            faults.add(event + ": " + trap.getMessage());
            if (vm.faultCount(trap.moduleName()) >= 3) {
                vm.disableModule(trap.moduleName());
            }
        });
    }

    List<String> faults() {
        return faults;
    }
}
