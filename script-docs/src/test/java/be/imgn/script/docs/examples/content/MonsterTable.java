package be.imgn.script.docs.examples.content;

import be.imgn.script.CompiledModule;
import be.imgn.script.Diagnostic;
import be.imgn.script.Engine;
import be.imgn.script.HostFunctionException;
import be.imgn.script.Inspection;
import be.imgn.script.Source;
import be.imgn.script.TypeInfo;
import be.imgn.script.Vm;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/// The game's table of monsters, read from the scripts that declare them, and checked as it is read.
final class MonsterTable {

    private final Map<String, MonsterDef> monsters = new LinkedHashMap<>();
    private final List<Diagnostic> problems = new ArrayList<>();
    private final List<String> spawned = new ArrayList<>();

    static Engine engine() {
        return Engine.builder()
                .declareStruct(MonsterDef.class)
                .mapEnum(Element.class, "monsters.undead.Element")
                .build();
    }

    void read(Vm vm, Source source) {
        var module = source.moduleName();
        for (var export : vm.exports(module)) {
            if (export.kind() == Inspection.Kind.CONSTANT
                    && export.type() instanceof TypeInfo.Struct struct
                    && struct.records().contains(MonsterDef.class)) {
                var monster = vm.value(module, export.name(), MonsterDef.class);
                if (monster.health() > 0) {
                    monsters.put(monster.name(), monster);
                } else {
                    problems.add(Diagnostic.error(
                            export.location(), "MONSTER01", "'" + monster.name() + "' needs some health", source));
                }
            }
        }
    }

    void check(CompiledModule module, Source source) {
        for (var export : module.exports()) {
            if (export.kind() == Inspection.Kind.FUNCTION && export.name().equals("dropRate")) {
                module.functionMismatch("dropRate", DropRate.class)
                        .ifPresent(message ->
                                problems.add(Diagnostic.error(export.location(), "MONSTER02", message, source)));
            }
        }
    }

    void spawn(String name) {
        if (!monsters.containsKey(name)) {
            throw new HostFunctionException("no monster named '" + name + "'");
        }
        spawned.add(name);
    }

    /// Adds `monster` to the table, as a script declaring it would.
    void add(MonsterDef monster) {
        monsters.put(monster.name(), monster);
    }

    /// Returns the monsters read, by name.
    Map<String, MonsterDef> monsters() {
        return monsters;
    }

    /// Returns the problems found while reading, one diagnostic each.
    List<Diagnostic> problems() {
        return problems;
    }

    /// Returns the names of the monsters spawned, in order.
    List<String> spawned() {
        return spawned;
    }
}
