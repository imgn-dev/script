package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.runtime.VmInvariants;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/// A `wait next;` changes when code runs, never what it computes (milestone 10 design 12, risk 1): each coroutine
/// source here, run with ticks until its coroutine ends, prints the same lines as the same source with its `wait
/// next;` statements removed, which runs to its end when it starts. The sources suspend in every place the
/// language allows, over locals of every kind, and change their collections between suspensions; the VM's
/// invariants hold after each tick. Both runs have the borrow checker on.
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class WaitTransparencyTest {

    /// The seconds of a tick of a 60 Hz game.
    private static final float FRAME = 1f / 60;

    /// The most ticks a source's coroutine takes to end.
    private static final int MOST_TICKS = 200;

    private static final String WAIT_NEXT = "wait next;";

    static List<String> sources() {
        return List.of("""
                coroutine fn sum(items: List<i32>) {
                    var total = 0;
                    for i, item in items {
                        wait next;
                        total += item * i;
                        print(total);
                    }
                    for i in 0..3 {
                        wait next;
                        total -= i;
                    }
                    print(total);
                }
                start sum([3, 1, 4, 1, 5]);
                """, """
                struct Bag { name: string, items: List<i32> }
                coroutine fn fill(first: Bag) {
                    var bag = first;
                    var copies: List<Bag> = [];
                    var n = 0;
                    while n < 4 {
                        wait next;
                        bag.items.add(n);
                        copies.add(bag);
                        wait next;
                        n += 1;
                    }
                    for copy in copies {
                        wait next;
                        print("${copy.name} ${copy.items.length}");
                    }
                    print(first.items.length);
                }
                start fill(Bag { name: "b", items: [9] });
                """, """
                enum Step { Move(i32), Say(string), Pause }
                coroutine fn play(steps: List<Step>) {
                    var position = 0;
                    for step in steps {
                        match step {
                            Step.Move(by) => {
                                wait next;
                                position += by;
                                print("at ${position}");
                            },
                            Step.Say(text) => {
                                wait next;
                                print(text);
                            },
                            Step.Pause => {
                                wait next;
                                continue;
                            },
                        }
                        if let Some(last) = steps.get(steps.length - 1) {
                            wait next;
                            if last == step { break; }
                        }
                    }
                    print("end ${position}");
                }
                start play([Step.Move(2), Step.Say("hi"), Step.Pause, Step.Move(-1), Step.Pause]);
                """, """
                coroutine fn scan(scores: Map<string, i32>, wanted: i32) {
                    var copy = scores;
                    for name, score in scores {
                        wait next;
                        copy[name] = score * 2;
                        copy.remove("c");
                        if score == wanted {
                            print("found ${name}");
                            wait next;
                            print("${copy.length} ${scores.length}");
                            return;
                        }
                    }
                    print("missing");
                }
                start scan(["a": 1, "b": 2, "c": 3, "d": 4], 4);
                """, """
                coroutine fn nest(rows: List<List<i32>>) {
                    var grid = rows;
                    var seen = 0;
                    for row in rows {
                        let width = row.length;
                        for cell in row {
                            wait next;
                            if cell % 2 == 0 { continue; }
                            seen += cell * width;
                        }
                        grid[0].add(seen);
                        {
                            let snapshot = grid;
                            wait next;
                            print("${snapshot[0].length} ${grid.length}");
                        }
                    }
                    let total = fn() => seen + grid[0].length;
                    wait next;
                    print(total());
                }
                start nest([[1, 2, 3], [5], []]);
                """, """
                coroutine fn shapes(n: i32) {
                    let point = vec3(1.0, 2.0, f32(n));
                    let maybe = if n > 2 { Some([n]) } else { None };
                    let outcome: Result<i32, string> = if n % 2 == 0 { Ok(n) } else { Err("odd") };
                    var scaled = point;
                    for i in 0..n {
                        wait next;
                        scaled = scaled * 2.0;
                    }
                    if let Some(items) = maybe {
                        wait next;
                        print(items[0]);
                    }
                    match outcome {
                        Ok(value) => {
                            wait next;
                            print(value);
                        },
                        Err(text) => print(text),
                    }
                    print("${scaled.x} ${scaled.z}");
                }
                start shapes(4);
                """);
    }

    @ParameterizedTest
    @MethodSource("sources")
    void aSourcePrintsTheSameLinesWithItsWaitsAsWithoutThem(String source) {
        assertThat(source).contains(WAIT_NEXT);

        var withWaits = run(source, true);
        var withoutWaits = run(source.replace(WAIT_NEXT, ""), false);

        assertThat(withWaits).isNotEmpty().containsExactlyElementsOf(withoutWaits);
    }

    /// Runs `source` on a VM with the borrow checker on, then, when `ticking`, runs ticks until no coroutine
    /// lives, checking the VM's invariants after each; returns what it printed.
    private static List<String> run(String source, boolean ticking) {
        var printed = new ArrayList<String>();
        var builder = Engine.builder();
        ApiAccess.factory().enableBorrowChecks(builder);
        var vm = builder.build().newVm(printed::add);
        vm.load(Source.of("transparent.script", source));
        VmInvariants.check(vm);
        var ticks = 0;
        while (liveCoroutines(vm) > 0) {
            assertThat(ticking).as("a source without waits ends when it starts").isTrue();
            assertThat(ticks++).as("ticks").isLessThan(MOST_TICKS);
            vm.advance(FRAME);
            VmInvariants.check(vm);
        }
        return printed;
    }

    private static int liveCoroutines(Vm vm) {
        return ApiAccess.factory().runtimeOf(vm).scheduler().liveCount();
    }
}
