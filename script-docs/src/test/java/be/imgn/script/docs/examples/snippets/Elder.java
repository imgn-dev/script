package be.imgn.script.docs.examples.snippets;

import be.imgn.script.Engine;
import be.imgn.script.Vm;
import be.imgn.script.docs.Fixture;

/// Defines the globals of [Dialogue]; once the block is loaded, builds the elder's dialogue and prints the lines
/// available, through a snippet.
final class Elder implements Fixture {

    @Override
    public Engine engine() {
        return Engine.create();
    }

    @Override
    public void prepare(Vm vm) {
        Dialogue.define(vm);
    }

    @Override
    public void run(Vm vm) {
        var dialogue = new Dialogue(vm);
        dialogue.addLine("Welcome, traveller.", "true");
        dialogue.addLine("The wolves took three sheep.", "wolvesLeft > 0");
        dialogue.addLine("Will you pay for news?", "party.gold >= 50");
        dialogue.addLine("You look trustworthy.", "roll(20) + character.current.MOD >= 12");
        dialogue.addLine("Back so soon?", "visits(\"elder\") > 1");
        if (!dialogue.problems().isEmpty()) {
            throw new IllegalStateException(dialogue.problems().toString());
        }
        for (var line : dialogue.available()) {
            vm.evaluate("print(\"" + line + "\");");
        }
    }
}
