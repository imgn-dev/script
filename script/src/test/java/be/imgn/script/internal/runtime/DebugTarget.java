package be.imgn.script.internal.runtime;

import be.imgn.script.Engine;
import be.imgn.script.Source;

/// The debuggee of [DebuggerTest] (milestone 9 design 7): loads two modules, calls a function of one that calls the
/// other's, then evaluates a snippet; then loads a module of a coroutine, starts it from the console and advances
/// the VM, which resumes it after its `wait` (milestone 10 design 8). The probe stops at fixed lines of [#COMBAT],
/// [#SNIPPET] and [#QUESTS], so their lines are part of the test.
public final class DebugTarget {

    static final String LIB = """
            export fn bonus(level: i32) -> i32 {
                let doubled = level * 2;
                return doubled + 1;
            }
            """;

    static final String COMBAT = """
            import lib;
            struct Point { x: f32, y: f32 }
            export fn update(level: i32) -> i32 {
                let speed = 1.5;
                let name = "goblin";
                let position = Point { x: 2.0, y: 3.0 };
                let gained = lib.bonus(level);
                return gained + level + i32(speed + position.x) + name.length;
            }
            """;

    static final String SNIPPET = """
            let base = 4;
            base * 3""";

    static final String QUESTS = """
            export coroutine fn intro(hero: string) {
                let greeting = "welcome";
                wait next;
                let line = greeting + ", " + hero;
                print(line);
            }
            """;

    private DebugTarget() {}

    public static void main(String[] arguments) {
        var vm = Engine.create().newVm(_ -> {});
        vm.load(Source.of("lib.script", LIB));
        vm.load(Source.of("combat.script", COMBAT));
        vm.call("combat", "update", 3);
        vm.evaluate(SNIPPET);
        vm.load(Source.of("quests.script", QUESTS));
        vm.console("quests", "start intro(\"hero\")");
        vm.advance(0.1f);
    }
}
