package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntSupplier;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;

/// Change notifications (milestone 9 design 3): when watches fire, what counts as a change, field paths, reloads,
/// batches, listeners that use the VM or throw, and cancellation.
public class WatchTest {

    private final List<String> heard = new ArrayList<>();
    private final List<String> printed = new ArrayList<>();

    /// Creates the test; public, as the class is, for the record it maps.
    public WatchTest() {}

    @Test
    void aWatchFiresOnceAfterEachOutermostCallThatChangedItsVariable() {
        var vm = newVm();
        vm.load(Source.of("m.script", """
                var hp = 10;
                export fn hit(n: i32) { hp -= n; hp -= n; }
                export fn bounce() { hp += 5; hp -= 5; }
                export fn read() -> i32 { return hp; }
                """));
        vm.watch("m", "hp", () -> heard.add("hp " + vm.call("m", "read")));

        vm.call("m", "hit", 1);
        vm.call("m", "bounce");
        vm.call("m", "read");
        vm.call("m", "hit", 2);

        assertThat(heard).containsExactly("hp 8", "hp 4");
    }

    @Test
    void nothingIsDeliveredInsideACallAndTheHostsWritesAreSeenAtItsEnd() {
        var vm = newVm();
        var gold = vm.defineVariable("gold", ScriptType.I32, 1);
        var rate = vm.defineVariable("rate", ScriptType.F32, 1f);
        var open = vm.defineVariable("open", ScriptType.BOOL, false);
        var name = vm.defineVariable("name", ScriptType.STRING, "a");
        vm.defineFunction("touch", IntUnaryOperator.class, n -> {
            gold.setInt(n);
            rate.setFloat(n);
            open.setBoolean(true);
            name.set("b" + n);
            heard.add("touched");
            return n;
        });
        vm.load(Source.of("m.script", "export fn run(n: i32) -> i32 { return touch(n) + touch(n + 1); }"));
        for (var path : List.of("gold", "rate", "open", "name")) {
            vm.watch(path, () -> heard.add(path));
        }

        vm.call("m", "run", 5);

        assertThat(heard).containsExactly("touched", "touched", "gold", "rate", "open", "name");
    }

    @Test
    void eachSetterDeliversOutsideACall() {
        var vm = newVm();
        var gold = vm.defineVariable("gold", ScriptType.I32, 1);
        var rate = vm.defineVariable("rate", ScriptType.F32, 1f);
        var open = vm.defineVariable("open", ScriptType.BOOL, false);
        var name = vm.defineVariable("name", ScriptType.STRING, "a");
        for (var path : List.of("gold", "rate", "open", "name")) {
            vm.watch(path, () -> heard.add(path));
        }

        gold.setInt(2);
        rate.setFloat(2f);
        open.setBoolean(true);
        name.set("b");
        name.set("b");
        vm.defineVariable("gold", ScriptType.I32, 7);

        assertThat(heard).containsExactly("gold", "rate", "open", "name", "gold");
    }

    @Test
    void aTrappingCallDeliversItsChangesAndKeepsItsTrap() {
        var vm = newVm();
        vm.load(Source.of("m.script", """
                var hp = 10;
                export fn crash(n: i32) -> i32 { hp = 0; return n / hp; }
                """));
        vm.watch("m", "hp", () -> {
            heard.add("hp");
            throw new IllegalStateException("listener");
        });

        assertThatThrownBy(() -> vm.call("m", "crash", 1)).isInstanceOfSatisfying(ScriptTrap.class, trap -> {
            assertThat(trap.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO);
            assertThat(trap.getSuppressed())
                    .singleElement()
                    .satisfies(suppressed -> assertThat(suppressed).hasMessage("listener"));
        });
        assertThat(heard).containsExactly("hp");
    }

    @Test
    void aTransactionDeliversItsCommitAndNotItsRollback() {
        var vm = newVm();
        vm.load(Source.of("m.script", """
                var hp = 10;
                export fn heal() { hp += 1; }
                export fn crash(n: i32) -> i32 { hp = 0; return n / hp; }
                """));
        vm.watch("m", "hp", () -> heard.add("hp"));

        assertThatThrownBy(() -> vm.transaction(() -> vm.call("m", "crash", 1))).isInstanceOf(ScriptTrap.class);
        assertThat(heard).isEmpty();
        vm.transaction(() -> {
            vm.call("m", "heal");
            vm.call("m", "heal");
            heard.add("committing");
        });

        assertThat(heard).containsExactly("committing", "hp");
    }

    @Test
    void aListenersExceptionLeavesTheCommittedTransactionAndARolledBackOneLeavesDeliveryOn() {
        var vm = newVm();
        vm.load(Source.of("m.script", """
                var hp = 10;
                export fn heal() { hp += 1; }
                export fn crash(n: i32) -> i32 { hp = 0; return n / hp; }
                """));
        vm.watch("m", "hp", () -> {
            heard.add("hp");
            throw new IllegalStateException("listener");
        });

        assertThatThrownBy(() -> vm.transaction(() -> vm.call("m", "crash", 1))).isInstanceOf(ScriptTrap.class);
        assertThatThrownBy(() -> vm.transaction(() -> vm.call("m", "heal")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("listener");
        assertThatThrownBy(() -> vm.call("m", "heal")).hasMessage("listener");

        assertThat(heard).containsExactly("hp", "hp");
    }

    @Test
    void elementWritesChangeAWatchedCollection() {
        var vm = newVm();
        vm.load(Source.of("m.script", """
                var scores = [1, 2, 3];
                var stock = ["a": 1];
                export fn set(i: i32, v: i32) { scores[i] = v; }
                export fn restock(v: i32) { stock["a"] = v; }
                """));
        vm.watch("m", "scores", () -> heard.add("scores"));
        vm.watch("m", "stock", () -> heard.add("stock"));

        vm.call("m", "set", 0, 1);
        vm.call("m", "restock", 1);
        vm.call("m", "set", 2, 9);
        vm.call("m", "restock", 2);

        assertThat(heard).containsExactly("scores", "stock");
    }

    @Test
    void aFieldPathFiresOnlyForItsField() {
        var vm = newVm();
        vm.defineVariable("player.position", ScriptType.of(Spot.class), new Spot(0, 0, 0));
        vm.load(Source.of("m.script", """
                enum Shape { Circle { radius: f32 }, Dot }
                struct Body { shape: Shape, mass: i32 }
                var body = Body { shape: Shape.Circle { radius: 1.0 }, mass: 1 };
                export fn grow() { body.shape = Shape.Circle { radius: 2.0 }; }
                export fn moveX() { player.position.x += 1.0; }
                export fn moveY() { player.position.y += 1.0; }
                """));
        vm.watch("player.position.x", () -> heard.add("x"));
        vm.watch("m", "body.shape", () -> heard.add("shape"));

        vm.call("m", "moveY");
        vm.call("m", "moveX");
        vm.call("m", "grow");

        assertThat(heard).containsExactly("x", "shape");
        assertThatThrownBy(() -> vm.watch("m", "body.shape.radius", () -> {}))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("a value of type Shape has no field 'radius' to watch");
        assertThatThrownBy(() -> vm.watch("m", "body.size", () -> {}))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("struct Body has no field 'size'");
        assertThatThrownBy(() -> vm.watch("m", "missing", () -> {}))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("module 'm' has no variable 'missing'");
        assertThatThrownBy(() -> vm.watch("absent", "x", () -> {}))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("no module named 'absent' is installed");
        assertThatThrownBy(() -> vm.watch("nowhere.x", () -> {}))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("'nowhere.x' names no global variable, nor a field of one");
    }

    @Test
    void floatsAreComparedByTheirBits() {
        var vm = newVm();
        var rate = vm.defineVariable("rate", ScriptType.F32, Float.NaN);
        vm.watch("rate", () -> heard.add(String.valueOf(rate.getFloat())));

        rate.setFloat(Float.intBitsToFloat(0x7fc00001));
        rate.setFloat(0f);
        rate.setFloat(0f);
        rate.setFloat(-0f);

        assertThat(heard).containsExactly("0.0", "-0.0");
    }

    @Test
    void aWatchFollowsItsVariableAcrossReloads() {
        var vm = newVm();
        vm.load(Source.of("m.script", "var hp = 10;\nexport fn hit() { hp -= 1; }"));
        vm.watch("m", "hp", () -> heard.add("hp"));

        vm.reload(List.of(Source.of("m.script", "var hp = 10;\nexport fn hit() { hp -= 2; }")));
        heard.add("kept");
        vm.reload(List.of(Source.of("m.script", "export fn hit() {}")), _ -> Resolution.drop());
        heard.add("removed");
        vm.call("m", "hit");
        vm.reload(List.of(Source.of("m.script", "var hp = 3;\nexport fn hit() { hp -= 1; }")));
        heard.add("returned");
        vm.reload(List.of(Source.of("m.script", "var hp = \"3\";\nexport fn hit() {}")), _ -> Resolution.reset());
        heard.add("changed");

        assertThat(heard).containsExactly("kept", "hp", "removed", "hp", "returned", "hp", "changed");
    }

    @Test
    void loadingSeveralModulesDeliversOnceAtTheEnd() {
        var vm = newVm();
        var gold = vm.defineVariable("gold", ScriptType.I32, 0);
        vm.watch("gold", () -> heard.add("gold " + gold.getInt()));

        vm.loadAll(List.of(
                Source.of("a.script", "gold += 1;"),
                Source.of("b.script", "gold += 1;"),
                Source.of("c.script", "gold += 1;")));
        vm.load(Source.of("d.script", "gold += 1;\ngold -= 1;"));
        vm.load(Source.of("e.script", "gold += 1;"));

        assertThat(heard).containsExactly("gold 3", "gold 4");
    }

    @Test
    void aListenerThatWritesIsDeliveredAtTheNextOutermostOperation() {
        var vm = newVm();
        vm.load(Source.of("m.script", """
                var hp = 10;
                var echo = 0;
                export fn hit() { hp -= 1; }
                export fn copy() { echo = hp; }
                """));
        vm.watch("m", "hp", () -> {
            heard.add("hp");
            vm.call("m", "copy");
        });
        vm.watch("m", "echo", () -> heard.add("echo"));

        vm.call("m", "hit");
        heard.add("between");
        vm.evaluate("1");

        assertThat(heard).containsExactly("hp", "between", "echo");
    }

    @Test
    void aListenersExceptionLeavesTheOtherWatchesPending() {
        var vm = newVm();
        vm.load(Source.of("m.script", "var a = 0;\nvar b = 0;\nexport fn bump() { a += 1; b += 1; }"));
        var failures = new int[] {1};
        vm.watch("m", "a", () -> {
            heard.add("a");
            if (failures[0]-- > 0) {
                throw new IllegalStateException("listener");
            }
        });
        vm.watch("m", "b", () -> heard.add("b"));

        assertThatThrownBy(() -> vm.call("m", "bump")).isExactlyInstanceOf(IllegalStateException.class);
        assertThat(heard).containsExactly("a");
        vm.evaluate("1");

        assertThat(heard).containsExactly("a", "b");
    }

    @Test
    void aWatchCancelledDuringADeliveryIsNotDelivered() {
        var vm = newVm();
        vm.load(Source.of("m.script", "var a = 0;\nvar b = 0;\nexport fn bump() { a += 1; b += 1; }"));
        var later = new Watch[1];
        var first = vm.watch("m", "a", () -> {
            heard.add("a");
            later[0].cancel();
        });
        later[0] = vm.watch("m", "b", () -> heard.add("b"));

        vm.call("m", "bump");
        first.cancel();
        first.cancel();
        vm.call("m", "bump");

        assertThat(heard).containsExactly("a");
        assertThat(first.isActive()).isFalse();
        assertThat(later[0].isActive()).isFalse();
    }

    @Test
    void aHandlerAndASnippetDeliverAsTheyReturn() {
        var vm = Engine.builder().declareEvent("tick", ScriptType.F32).build().newVm(printed::add);
        vm.load(Source.of("m.script", "var ticks = 0;\non tick(dt) { ticks += 1; }"));
        vm.watch("m", "ticks", () -> heard.add("ticks"));
        var raise = vm.snippet("events.tick.raise(1.0);\nevents.tick.raise(1.0);\n1", IntSupplier.class);

        vm.raise("tick", 1f);
        assertThat(raise.getAsInt()).isEqualTo(1);

        assertThat(heard).containsExactly("ticks", "ticks");
    }

    @Test
    void aRestoredVmHasNoWatches() {
        var engine = Engine.builder().build();
        var vm = engine.newVm(printed::add);
        var module = vm.load(Source.of("m.script", "var hp = 1;\nexport fn hit() { hp -= 1; }"));
        vm.watch("m", "hp", () -> heard.add("hp"));
        var save = SavedVm.parse(vm.save());
        var restored = engine.newVm(printed::add);

        restored.restore(save, List.of(module));
        restored.call("m", "hit");

        assertThat(heard).isEmpty();
    }

    /// A reload that gives the variable another type is a change, even where the new value's scalars hold the same
    /// bits as the old one's: `1` and `true`, `0` and `0.0`.
    @Test
    void aReloadThatChangesTheTypeIsAChangeWhateverTheBits() {
        var vm = newVm();
        vm.load(Source.of("m.script", "var x = 1;\nvar y = 0;"));
        vm.watch("m", "x", () -> heard.add("x"));
        vm.watch("m", "y", () -> heard.add("y"));

        vm.reload(List.of(Source.of("m.script", "var x = true;\nvar y = 0.0;")), _ -> Resolution.reset());
        heard.add("reloaded");
        vm.reload(List.of(Source.of("m.script", "var x = true;\nvar y = 0.0;")));

        assertThat(heard).containsExactly("x", "y", "reloaded");
    }

    @Test
    void aJavaObjectIsComparedByIdentityNotByEquals() {
        var vm = Engine.builder().declareClass(Tag.class).build().newVm(printed::add);
        var first = new Tag("a");
        var tag = vm.defineVariable("tag", ScriptType.of(Tag.class), first);
        vm.watch("tag", () -> heard.add("tag"));

        tag.set(first);
        heard.add("same");
        tag.set(new Tag("a"));

        assertThat(new Tag("a")).isEqualTo(first);
        assertThat(heard).containsExactly("same", "tag");
    }

    @Test
    void anInstalledReloadDeliversOnceAfterItsInitialisers() {
        var engine = Engine.create();
        var vm = engine.newVm(printed::add);
        var gold = vm.defineVariable("gold", ScriptType.I32, 0);
        vm.load(Source.of("m.script", "var hp = 10;\nexport fn hit() { hp -= 1; }"));
        vm.watch("gold", () -> heard.add("gold " + gold.getInt()));
        vm.watch("m", "hp", () -> heard.add("hp"));
        var compiled = engine.compileReload(List.of(Source.of("m.script", """
                        var hp = 10;
                        var first = grow();
                        var second = grow();
                        fn grow() -> i32 { gold += 1; return gold; }
                        export fn hit() { hp -= 1; }
                        """)), vm.definitions());

        vm.installReload(compiled, Migration.DEFAULT);

        assertThat(heard).containsExactly("gold 2");
    }

    /// A restore whose initialiser traps leaves the VM unusable (milestone 7 design 10.3): the changes its
    /// initialisers made are not delivered, since no listener may use the VM.
    @Test
    void aFailedRestoreDeliversNothing() {
        var engine = Engine.create();
        var saved = engine.newVm(printed::add);
        saved.defineVariable("gold", ScriptType.I32, 0);
        saved.load(Source.of("m.script", "var n = 1;"));
        var bytes = saved.save();
        var vm = engine.newVm(printed::add);
        vm.defineVariable("gold", ScriptType.I32, 0);
        vm.watch("gold", () -> heard.add("gold"));
        var modules = engine.compileAll(List.of(Source.of("m.script", """
                        var n = 1;
                        fn grow() -> i32 { gold += 1; return gold; }
                        var grown = grow();
                        var broken = 1 / (n - 1);
                        """)), vm.definitions());

        assertThatThrownBy(() -> vm.restore(SavedVm.parse(bytes), modules)).isInstanceOf(ScriptTrap.class);

        assertThat(heard).isEmpty();
        assertThatThrownBy(() -> vm.evaluate("1"))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage("this VM's restore failed; create a new VM");
    }

    private Vm newVm() {
        return Engine.builder().mapRecord(Spot.class, "vec3").build().newVm(printed::add);
    }

    /// The record of a `vec3` host variable.
    ///
    /// @param x the first component
    /// @param y the second component
    /// @param z the third component
    public record Spot(float x, float y, float z) {}

    /// A Java class whose instances are equal by name, to tell sameness from `equals`.
    public static final class Tag {

        private final String name;

        /// Creates the tag `name`.
        ///
        /// @param name the tag's name
        public Tag(String name) {
            this.name = name;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Tag tag && tag.name.equals(name);
        }

        @Override
        public int hashCode() {
            return name.hashCode();
        }
    }
}
