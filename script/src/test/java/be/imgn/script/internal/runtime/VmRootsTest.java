package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import be.imgn.script.Engine;
import be.imgn.script.HostArrayFixtures;
import be.imgn.script.SavedVm;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import be.imgn.script.internal.ApiAccess;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/// The one enumeration of a VM's roots ([VmRoots], milestone 8 design TX4), which the recount, the save and
/// transactions read: a VM holding every kind of root lists each once, and each consumer sees each kind. A kind left
/// out of one consumer fails here: the recount's walk then disagrees with the counters ([VmInvariants]), a change to
/// it leaves the save's bytes unchanged, or a rolled-back transaction leaves the change in place.
class VmRootsTest {

    private static final Engine ENGINE = Engine.builder()
            .declareEvent("tick", ScriptType.F32)
            .declareStruct(HostArrayFixtures.Vector.class)
            .declareHostArray("cells", ScriptType.I32)
            .saveHostArray("cells")
            .declareHostArray("scratch", ScriptType.I32)
            .build();

    /// A module with a variable of each kind of cell, and subscriptions active and cancelled, beside a declared
    /// handler.
    private static final String MODULE = """
            var count = 1;
            var name = "a";
            var ratio = 0.5;
            var lit = true;
            var maybe: string? = null;
            var lists = [[1], [2]];
            var position = Vector { x: 1.0, y: 2.0 };
            var f: fn() -> i32 = fn() => 1;
            fn listen(captured: List<i32>) -> Subscription {
                return events.tick.subscribe(fn(dt: f32) => print("${captured.length}"));
            }
            var active = listen([1, 2]);
            var cancelled = listen([3]);
            on tick(dt: f32) { count += 1; }
            export fn init() { cancelled.cancel(); }
            export fn change(kind: i32) {
                if kind == 0 {
                    count += 1;
                } else if kind == 1 {
                    name = "b";
                } else if kind == 2 {
                    maybe = "c";
                } else if kind == 3 {
                    lists[0].add(5);
                } else if kind == 4 {
                    position.x = 7.0;
                } else if kind == 5 {
                    f = fn() => 2;
                } else if kind == 6 {
                    active.cancel();
                } else {
                    listen([4]);
                }
            }
            """;

    @Test
    void everyRootIsListedOnce() {
        var vm = newVm();
        var runtime = ApiAccess.factory().runtimeOf(vm);
        var roots = runtime.roots();

        var cells = new ArrayList<Object>();
        var names = new ArrayList<String>();
        for (var module : roots.modules()) {
            for (var cell : VmRoots.cellsOf(module)) {
                cells.add(cell.cell());
                names.add(cell.name());
            }
            assertThat(cells).hasSize(module.links().cellCount());
        }
        var distinct = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
        distinct.addAll(cells);

        assertThat(distinct).hasSameSizeAs(cells);
        assertThat(names)
                .containsExactly(
                        "m.count",
                        "m.name",
                        "m.ratio",
                        "m.lit",
                        "m.maybe",
                        "m.lists",
                        "m.position$x",
                        "m.position$y",
                        "m.f",
                        "m.active",
                        "m.cancelled");
        assertThat(roots.hostVariables())
                .extracting(entry -> entry.record().path())
                .containsExactly("gold", "spot");
        assertThat(roots.registries()).extracting(registry -> registry.path()).containsExactly("tick");
        assertThat(roots.registries().getFirst().entries()).hasSize(2);
        assertThat(roots.hostArrays()).extracting(HostArrayBinding::name).containsExactly("cells", "scratch");
        assertThat(roots.savedHostArrays()).extracting(HostArrayBinding::name).containsExactly("cells");
        assertThat(roots.countRoots())
                .extracting(VmCounts.Root::name)
                .doesNotHaveDuplicates()
                .contains(
                        "cells", "scratch", "m.lists", "m.f", "events.tick[0] (module m)", "events.tick[1] (module m)");
        VmInvariants.check(vm);
    }

    /// Each kind of root, changed by a call or by the host: the save sees the change, and a rolled-back
    /// transaction undoes it; the recount's walk agrees with the counters after each.
    @ParameterizedTest
    @MethodSource("changes")
    void eachConsumerSeesEachKind(String kind, Consumer<Vm> change) {
        var vm = newVm();
        var before = vm.save();

        var thrown = catchThrowable(() -> vm.transaction(() -> {
            change.accept(vm);
            throw new IllegalStateException(kind);
        }));
        VmInvariants.check(vm);
        var afterRollback = vm.save();
        change.accept(vm);
        VmInvariants.check(vm);

        assertThat(thrown).hasMessage(kind);
        assertThat(afterRollback).as("a transaction restores %s", kind).isEqualTo(before);
        assertThat(vm.save()).as("the save sees %s", kind).isNotEqualTo(before);
    }

    static List<Object[]> changes() {
        return List.of(
                change("a scalar cell", vm -> vm.call("m", "change", 0)),
                change("a string cell", vm -> vm.call("m", "change", 1)),
                change("a nullable cell", vm -> vm.call("m", "change", 2)),
                change("a nested collection", vm -> vm.call("m", "change", 3)),
                change("a struct's cells", vm -> vm.call("m", "change", 4)),
                change("a function value", vm -> vm.call("m", "change", 5)),
                change("a subscription cancelled", vm -> vm.call("m", "change", 6)),
                change("a subscription made", vm -> vm.call("m", "change", 7)),
                change("a host variable", vm -> vm.variable("gold").setInt(9)),
                change("a host struct variable", vm -> vm.evaluate("spot.y = 5.0;")),
                change("the generator", vm -> vm.random().nextI32(6)),
                change("a saved host array", vm -> vm.evaluate("cells[1] = 9;")));
    }

    private static Object[] change(String kind, Consumer<Vm> change) {
        return new Object[] {kind, change};
    }

    /// The roots a restore's initialiser sees include the restored subscriptions not listed yet, which the recount
    /// counts.
    @Test
    void pendingSubscriptionsAreRootsDuringARestore() {
        var saved = newVm();
        var bytes = SavedVm.parse(saved.save());
        var target = ENGINE.newVm(_ -> {});
        var seen = new ArrayList<String>();
        var runtime = ApiAccess.factory().runtimeOf(target);
        IntUnaryOperator probe = value -> {
            runtime.countRoots().forEach(root -> seen.add(root.name()));
            VmInvariants.checkMidCall(target);
            return value;
        };
        bind(target);
        target.defineFunction("probe", IntUnaryOperator.class, probe);
        var modules = ENGINE.compileAll(
                List.of(Source.of("m.script", MODULE + "var added = probe(1);\n")), target.definitions());

        target.restore(bytes, modules);

        assertThat(seen).contains("restored events.tick (module m)");
        VmInvariants.check(target);
    }

    private static Vm newVm() {
        var vm = ENGINE.newVm(_ -> {});
        bind(vm);
        vm.load(Source.of("m.script", MODULE));
        vm.call("m", "init");
        return vm;
    }

    private static void bind(Vm vm) {
        vm.defineVariable("gold", ScriptType.I32, 1);
        vm.defineVariable("spot", ScriptType.of(HostArrayFixtures.Vector.class), new HostArrayFixtures.Vector(1, 2));
        vm.hostArray("cells").bind(2, new int[] {1, 2});
        vm.hostArray("scratch").bind(2, new int[] {1, 2});
    }
}
