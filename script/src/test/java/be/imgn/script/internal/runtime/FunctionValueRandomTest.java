package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.internal.ApiAccess;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.IntBinaryOperator;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// A randomised test of function values (milestone 6 design 13, "Ownership"): lambdas capturing nested
/// collections, structs holding them and other function values are stored in lists, map values, struct fields
/// and module variables, subscribed to an event, raised and cancelled, called, shared, replaced and released,
/// while the collections they captured change. The borrow checker is on, and [VmInvariants#check], which compares
/// every count with a recount, runs after each step. Each seed gives the same steps on every run.
class FunctionValueRandomTest {

    private static final int STEPS = 400;

    private static final int OPERATIONS = 15;

    /// The module the steps run in: `make` creates a lambda of one of three shapes, each capturing collections
    /// that `nested` shares, and `step` runs one operation.
    private static final String MODULE = """
            struct Box { f: fn() -> i32, items: List<List<i32>> }
            var nested: List<List<i32>> = [[1], [2, 3]];
            var slots: List<fn() -> i32> = [];
            var held: fn() -> i32 = fn() => 0;
            var named: Map<string, fn() -> i32> = [:];
            var boxes: List<Box> = [];
            var subscriptions: List<Subscription> = [];
            var ticks = 0;

            fn make(k: i32) -> fn() -> i32 {
                let rows = nested;
                let row = nested[k % nested.length];
                let box = Box { f: held, items: rows };
                if k % 3 == 0 {
                    return fn() => rows.length + row.length + k;
                }
                if k % 3 == 1 {
                    return fn() => box.items.length + box.f() % 1000;
                }
                return fn() -> i32 {
                    var total = 0;
                    for r in rows {
                        total += r.length;
                    }
                    return total;
                };
            }

            fn callAll() -> i32 {
                var total = held() % 1000;
                for f in slots {
                    total += f() % 1000;
                }
                for _, f in named {
                    total += f() % 1000;
                }
                for b in boxes {
                    total += b.f() % 1000;
                }
                return total;
            }

            export fn step(op: i32, k: i32) -> i32 {
                match op {
                    0 => { slots.add(make(k)); }
                    1 => { held = make(k); }
                    2 => { named["k${k % 3}"] = make(k); }
                    3 => { boxes.add(Box { f: make(k), items: nested }); }
                    4 => { nested[k % nested.length].add(k); }
                    5 => { nested.add([k]); }
                    6 => { return callAll(); }
                    7 => { if slots.length > 0 { let _ = slots.removeAt(k % slots.length); } }
                    8 => { if boxes.length > 0 { boxes[k % boxes.length].f = held; } else { named.clear(); } }
                    9 => { if slots.length > 0 { held = slots[k % slots.length]; } }
                    10 => {
                        let f = held;
                        held = fn() => f() % 1000 + 1;
                    }
                    11 => {
                        let f = make(k);
                        subscriptions.add(events.tick.subscribe(fn(dt) { ticks = (ticks + f()) % 1000; }));
                    }
                    12 => { if subscriptions.length > 0 { subscriptions[k % subscriptions.length].cancel(); } }
                    13 => { events.tick.raise(1.0); }
                    _ => {
                        for s in subscriptions {
                            s.cancel();
                        }
                        subscriptions = [];
                        slots = [];
                        if nested.length > 4 { nested = [[k]]; }
                    }
                }
                return 0;
            }
            """;

    @ParameterizedTest
    @ValueSource(longs = {1L, 2L, 3L, 42L, 2_026L})
    void randomStepsKeepExactCounts(long seed) {
        var lines = new ArrayList<String>();
        var builder = Engine.builder().declareEvent("tick", ScriptType.F32);
        ApiAccess.factory().enableBorrowChecks(builder);
        var vm = builder.build().newVm(lines::add);
        vm.load(Source.of("random.script", MODULE));
        var step = vm.function("random", "step", IntBinaryOperator.class);
        var random = new Random(seed);
        var done = new ArrayList<String>();
        for (var index = 0; index < STEPS; index++) {
            var operation = random.nextInt(OPERATIONS);
            var argument = random.nextInt(100);
            done.add(operation + "(" + argument + ")");
            var result = step.applyAsInt(operation, argument);
            try {
                assertThat(result).isNotNegative();
                VmInvariants.check(vm);
            } catch (AssertionError error) {
                throw new AssertionError("after the steps " + done + ": " + error.getMessage(), error);
            }
        }
        // The last steps release everything the module variables hold but their own values.
        assertThat(step.applyAsInt(OPERATIONS - 1, 0)).isZero();
        VmInvariants.check(vm);
        assertThat(lines).isEqualTo(List.of());
    }
}
