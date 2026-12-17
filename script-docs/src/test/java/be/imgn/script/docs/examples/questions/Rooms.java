package be.imgn.script.docs.examples.questions;

import be.imgn.script.Engine;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import java.util.ArrayList;
import java.util.List;

/// A server that runs one VM per room, all from scripts it compiles once.
final class Rooms {

    private Rooms() {}

    /// Starts `count` rooms.
    static List<Vm> open(Engine engine, List<Source> scripts, int count) {
        var rooms = new ArrayList<Vm>();
        for (var room = 0; room < count; room++) {
            rooms.add(engine.newVm(line -> {}));
        }
        var compiled = engine.compileAll(scripts, rooms.getFirst().definitions());
        for (var vm : rooms) {
            compiled.forEach(vm::install);
        }
        return rooms;
    }
}
