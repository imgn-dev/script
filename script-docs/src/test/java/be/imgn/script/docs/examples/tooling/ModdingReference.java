package be.imgn.script.docs.examples.tooling;

import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import java.util.List;
import java.util.Optional;
import java.util.function.IntUnaryOperator;

/// The reference a game generates for its modders from what its engine offers scripts.
final class ModdingReference {

    private ModdingReference() {}

    /// Returns the game's engine, every definition described.
    static Engine engine() {
        return Engine.builder()
                .defineFunction("dice.roll", IntUnaryOperator.class, sides -> sides, "Rolls a die of that many sides.")
                .defineConstant("rules.maxLevel", ScriptType.I32, 50, "The highest level a hero reaches.")
                .declareClass(
                        Lantern.class,
                        lantern -> lantern.description("A lantern a hero carries.")
                                .describe("burn", "Burns some oil; a lantern never holds less than none.")
                                .describe("oil", "The oil left."))
                .declareEvent("night.fell", List.of(), "Raised when night falls.")
                .build();
    }

    /// Writes the reference of what scripts reach, in Markdown.
    static String reference(Engine engine) {
        var definitions = engine.definitions();
        var text = new StringBuilder("# Modding API\n\n## Functions\n\n");
        for (var function : definitions.functions()) {
            entry(text, function.name() + ": " + function.type().name(), function.description());
        }
        text.append("\n## Constants\n\n");
        for (var constant : definitions.constants()) {
            entry(text, constant.name() + ": " + constant.type().name(), constant.description());
        }
        text.append("\n## Events\n\n");
        for (var event : definitions.events()) {
            entry(text, "on " + event.toString(), event.description());
        }
        for (var type : definitions.classes()) {
            text.append("\n## ").append(type.name()).append("\n\n");
            type.description().ifPresent(description -> text.append(description).append("\n\n"));
            for (var constructor : type.constructors()) {
                entry(text, constructor.toString(), constructor.description());
            }
            for (var method : type.methods()) {
                entry(text, method.toString(), method.description());
            }
            for (var field : type.fields()) {
                entry(text, field.toString(), field.description());
            }
        }
        return text.toString();
    }

    private static void entry(StringBuilder text, String signature, Optional<String> description) {
        text.append("- `").append(signature).append('`');
        description.ifPresent(line -> text.append(": ").append(line));
        text.append('\n');
    }
}
