package be.imgn.script.docs.examples.content;

import be.imgn.script.Engine;
import be.imgn.script.Vm;
import be.imgn.script.docs.Fixture;

/// The engine of [MonsterTable], with `monsters.spawn` defined on a table that knows the skeleton.
final class Crypt implements Fixture {

    @Override
    public Engine engine() {
        return MonsterTable.engine();
    }

    @Override
    public void prepare(Vm vm) {
        var table = new MonsterTable();
        table.add(new MonsterDef("skeleton", 30, 4));
        vm.defineFunction("monsters.spawn", Spawner.class, table::spawn);
    }
}
