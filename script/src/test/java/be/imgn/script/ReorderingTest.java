package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.internal.runtime.VmInvariants;
import java.util.Arrays;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// The sorts and `removeWhere` that milestone 9's performance pass measured (design 9, P1 and P2), through
/// scripts, in an unmetered and a metered VM: `sort()` of `i32` arrays and lists gives the sorted values on every
/// shape of input, and `removeWhere` over primitive-only and mixed elements keeps the right ones and leaves the
/// counts and, in a metered VM, the VM's size exact ([VmInvariants]), a predicate's trap included.
class ReorderingTest {

    private static final int COUNT = 5_000;

    private static final String SORTS = """
            var list: List<i32> = [];
            var array = Array.filled(5000, 0);

            fn next(seed: i32) -> i32 {
                return (seed * 75 + 74) % 65537;
            }

            // The values of one input of `kind`: 0 random, 1 ascending, 2 descending, 3 eight ascending runs, 4 three
            // values only; negatives among them.
            fn value(kind: i32, index: i32, seed: i32) -> i32 {
                return match kind {
                    0 => seed - 32768,
                    1 => index * 2 - 5000,
                    2 => 5000 - index * 2,
                    3 => (index % 625) * 3 - index / 625,
                    _ => seed % 3 - 1,
                };
            }

            export fn fill(kind: i32) {
                list.clear();
                var seed = 1;
                var index = 0;
                while index < 5000 {
                    seed = next(seed);
                    let v = value(kind, index, seed);
                    list.add(v);
                    array[index] = v;
                    index += 1;
                }
            }

            export fn sortBoth(descending: i32) {
                if descending == 1 {
                    list.sortDescending();
                    array.sortDescending();
                } else {
                    list.sort();
                    array.sort();
                }
            }

            export fn listAt(index: i32) -> i32 {
                return list[index];
            }

            export fn arrayAt(index: i32) -> i32 {
                return array[index];
            }
            """;

    private static final String REMOVALS = """
            struct Unit { hp: i32, x: f32, alive: bool }
            enum Drop { Gold(i32), Bag(List<i32>), Nothing }
            struct Mixed { hp: i32, name: string, loot: List<i32>, drop: Drop, step: fn(i32) -> i32 }

            var units: List<Unit> = [];
            var mixed: List<Mixed> = [];
            var rows: List<List<i32>> = [];
            var steps: List<fn(i32) -> i32> = [];

            export fn fill() {
                var index = 0;
                while index < 300 {
                    let i = index;
                    units.add(Unit { hp: i, x: f32(i) * 0.5, alive: i % 2 == 0 });
                    let drop = match i % 3 { 0 => Drop.Gold(i), 1 => Drop.Bag([i, i]), _ => Drop.Nothing };
                    mixed.add(Mixed { hp: i, name: "m${i}", loot: [i], drop: drop, step: fn(x) => x + i });
                    rows.add([i]);
                    steps.add(fn(x) => x * i);
                    index += 1;
                }
            }

            export fn removeSome() -> i32 {
                let a = units.removeWhere(fn(u) => u.hp % 3 == 0 || !u.alive);
                let b = mixed.removeWhere(fn(m) => m.hp % 4 != 1);
                let c = rows.removeWhere(fn(r) => r[0] % 5 == 0);
                let d = steps.removeWhere(fn(s) => s(1) % 2 == 1);
                return a + b + c + d;
            }

            export fn removeTrapping() -> i32 {
                return mixed.removeWhere(fn(m) => 10 / (m.hp - 61) > 100);
            }

            export fn summary() -> i32 {
                var sum = 0;
                for u in units { sum += u.hp + i32(u.x * 2.0); }
                for m in mixed { sum += m.hp + m.loot[0] + m.step(1) + m.name.length; }
                for r in rows { sum += r[0]; }
                for s in steps { sum += s(1); }
                return sum;
            }

            export fn counts() -> i32 {
                return units.length * 1000000 + mixed.length * 10000 + rows.length * 100 + steps.length % 100;
            }
            """;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void sortingI32ArraysAndListsGivesTheSortedValuesOnEveryShapeOfInput(boolean metered) {
        var vm = newVm(metered, "sorts", SORTS);
        var fill = vm.function("sorts", "fill", IntConsumer.class);
        var sortBoth = vm.function("sorts", "sortBoth", IntConsumer.class);
        var listAt = vm.function("sorts", "listAt", IntUnaryOperator.class);
        var arrayAt = vm.function("sorts", "arrayAt", IntUnaryOperator.class);
        for (var kind = 0; kind < 5; kind++) {
            for (var descending = 0; descending < 2; descending++) {
                fill.accept(kind);
                var expected = expectedValues(kind);
                Arrays.sort(expected);
                if (descending == 1) {
                    reverse(expected);
                }

                sortBoth.accept(descending);

                var list = new int[COUNT];
                var array = new int[COUNT];
                for (var index = 0; index < COUNT; index++) {
                    list[index] = listAt.applyAsInt(index);
                    array[index] = arrayAt.applyAsInt(index);
                }
                assertThat(list)
                        .as("list, kind %d, descending %d", kind, descending)
                        .containsExactly(expected);
                assertThat(array)
                        .as("array, kind %d, descending %d", kind, descending)
                        .containsExactly(expected);
                VmInvariants.check(vm);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void removeWhereKeepsTheRightElementsAndLeavesCountsAndSizeExact(boolean metered) {
        var vm = newVm(metered, "removals", REMOVALS);
        vm.function("removals", "fill", Runnable.class).run();
        var counts = vm.function("removals", "counts", IntSupplier.class);
        var summary = vm.function("removals", "summary", IntSupplier.class);
        var expected = expectedRemovals();

        assertThat(vm.function("removals", "removeSome", IntSupplier.class).getAsInt())
                .isEqualTo(expected.removed());
        VmInvariants.check(vm);
        assertThat(counts.getAsInt()).isEqualTo(expected.counts());
        assertThat(summary.getAsInt()).isEqualTo(expected.summary());

        assertThatThrownBy(() -> vm.function("removals", "removeTrapping", IntSupplier.class)
                        .getAsInt())
                .isInstanceOfSatisfying(
                        ScriptTrap.class, trap -> assertThat(trap.kind()).isEqualTo(TrapKind.INTEGER_DIVISION_BY_ZERO));
        VmInvariants.check(vm);
        assertThat(counts.getAsInt()).isEqualTo(expected.counts());
        assertThat(summary.getAsInt()).isEqualTo(expected.summary());
    }

    private static Vm newVm(boolean metered, String moduleName, String text) {
        var vm = Engine.builder().metering(metered).build().newVm(_ -> {});
        vm.load(Source.of(moduleName + ".script", text));
        return vm;
    }

    /// Returns the values `fill(kind)` of [#SORTS] writes, computed as the script computes them.
    private static int[] expectedValues(int kind) {
        var values = new int[COUNT];
        var seed = 1;
        for (var index = 0; index < COUNT; index++) {
            seed = (seed * 75 + 74) % 65537;
            values[index] = switch (kind) {
                case 0 -> seed - 32768;
                case 1 -> index * 2 - COUNT;
                case 2 -> COUNT - index * 2;
                case 3 -> (index % 625) * 3 - index / 625;
                default -> seed % 3 - 1;
            };
        }
        return values;
    }

    private static void reverse(int[] values) {
        for (var low = 0; low < values.length / 2; low++) {
            var high = values.length - 1 - low;
            var held = values[low];
            values[low] = values[high];
            values[high] = held;
        }
    }

    /// Returns what `removeSome()`, `counts()` and `summary()` of [#REMOVALS] return, computed as the script
    /// computes them.
    private static Removals expectedRemovals() {
        var removed = 0;
        var summary = 0;
        var units = 0;
        var mixed = 0;
        var rows = 0;
        var steps = 0;
        for (var i = 0; i < 300; i++) {
            if (i % 3 == 0 || i % 2 != 0) {
                removed++;
            } else {
                units++;
                summary += i + i;
            }
            if (i % 4 != 1) {
                removed++;
            } else {
                mixed++;
                summary += i + i + (1 + i) + ("m" + i).length();
            }
            if (i % 5 == 0) {
                removed++;
            } else {
                rows++;
                summary += i;
            }
            if (i % 2 == 1) {
                removed++;
            } else {
                steps++;
                summary += i;
            }
        }
        return new Removals(removed, units * 1_000_000 + mixed * 10_000 + rows * 100 + steps % 100, summary);
    }

    private record Removals(int removed, int counts, int summary) {}
}
