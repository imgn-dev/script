package be.imgn.script.testsuite;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Engine;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.compiler.LinkageRequest;
import be.imgn.script.internal.runtime.VmInvariants;
import be.imgn.script.internal.vm.GlobalScope;
import java.lang.classfile.ClassFile;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/// The whole coroutine transformation (milestone 10 design 4.2 to 4.5): every class the suite's coroutine files
/// compile verifies; a coroutine whose locals hold every kind of value keeps them across its suspensions, the
/// VM's counts holding at each tick, since its frame holds what its counted locals own; a local released before a
/// suspension is no frame variable; and the body fingerprint of design 6.2 changes with the coroutine's own code
/// only.
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class CoroutineTransformTest {

    /// The seconds of a tick of a 60 Hz game.
    private static final float FRAME = 1f / 60;

    /// The ticks after which every coroutine of [#EVERY_KIND] has ended.
    private static final int TICKS = 4;

    /// A coroutine whose locals hold a value of every kind across its suspensions: scalars, a string, a
    /// vector, structs with and without a collection, sum types, `Option` and `Result` with collection
    /// payloads, an array, a list, a map, nested lists, a function value, a capturing lambda and a coroutine
    /// handle; it also changes some of them between suspensions and iterates a list of structs and a map
    /// across suspensions.
    private static final String EVERY_KIND = """
            struct Hit { at: i32, by: f32 }
            struct Bag { name: string, items: List<i32> }
            enum Shape { Dot, Circle(f32), Group(List<i32>) }
            fn twice(n: i32) -> i32 { return n * 2; }
            coroutine fn idle() { wait next; }
            coroutine fn keep(seed: i32, bag: Bag, names: List<string>) {
                let count = seed;
                var ratio = 0.5;
                let flag = true;
                var text = "t${seed}";
                let position = vec3(1.0, 2.0, 3.0);
                let hit = Hit { at: seed, by: 1.5 };
                var held = bag;
                let shape = Shape.Group([seed, seed + 1]);
                let dot = Shape.Dot;
                let maybe = Some([seed]);
                let outcome: Result<List<i32>, string> = Ok([seed, seed]);
                var grid = [[1, 2], [3]];
                let array = [0.5, 1.5];
                var scores = ["a": seed];
                let named = twice;
                let adder = fn(x: i32) => x + held.items.length;
                let handle = start idle();
                wait next;
                ratio = ratio * 2.0;
                text = "${text}!";
                held.items.add(9);
                grid[0].add(7);
                scores["b"] = 2;
                for h in [hit, Hit { at: 5, by: 0.25 }] {
                    wait next;
                    print("${h.at} ${h.by}");
                }
                for key, score in scores {
                    wait next;
                    print("${key} ${score}");
                }
                print("${count} ${ratio} ${flag} ${text} ${position.z} ${hit.at}");
                print("${held.name} ${held.items.length} ${bag.items.length} ${names.length}");
                match shape {
                    Shape.Group(items) => print(items.length),
                    _ => print("other"),
                }
                print(dot == Shape.Dot);
                if let Some(items) = maybe { print(items[0]); }
                if let Ok(items) = outcome { print(items.length); }
                print("${grid[0].length} ${array[1]} ${scores.length} ${named(3)} ${adder(1)} ${handle.done}");
            }
            start keep(4, Bag { name: "bag", items: [1, 2] }, ["Olena", "Taras"]);
            """;

    private final List<String> printed = new ArrayList<>();

    static Stream<Path> coroutineFiles() {
        return SuiteFiles.childrenOf(SuiteFiles.suiteRoot().resolve("coroutines")).stream();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("coroutineFiles")
    void everyClassOfEachCoroutineFileVerifies(Path file) {
        var script = TestScriptParser.parse(SuiteFiles.sourceNameOf(file), SuiteFiles.read(file));

        var outcome = StandardTestHost.run(script);

        assertThat(outcome.classProblems()).isEmpty();
        if (!script.metered() && outcome.diagnostics().isEmpty()) {
            assertThat(outcome.classes()).isNotEmpty();
        }
        for (var generated : outcome.classes()) {
            assertThat(ClassFile.of().verify(generated.classBytes()))
                    .as(generated.binaryName())
                    .isEmpty();
        }
    }

    @Test
    void aCoroutineKeepsLocalsOfEveryKindAcrossItsSuspensions() {
        var builder = Engine.builder();
        ApiAccess.factory().enableBorrowChecks(builder);
        var vm = builder.build().newVm(printed::add);
        vm.load(Source.of("kinds.script", EVERY_KIND));
        VmInvariants.check(vm);

        for (var tick = 0; tick < TICKS + 2; tick++) {
            vm.advance(FRAME);
            VmInvariants.check(vm);
        }

        assertThat(printed)
                .containsExactly(
                        "4 1.5",
                        "5 0.25",
                        "a 4",
                        "b 2",
                        "4 1.0 true t4! 3.0 4",
                        "bag 3 2 2",
                        "2",
                        "true",
                        "4",
                        "2",
                        "3 1.5 2 6 3 true");
        assertThat(liveCoroutines(vm)).isZero();
    }

    @Test
    void cancellingSuspendedCoroutinesReleasesWhatTheirFramesHold() {
        var vm = Engine.builder().build().newVm(printed::add);
        vm.load(Source.of("cancelled.script", """
                var kept: List<List<i32>> = [[1, 2], [3]];
                var handles: List<Coroutine> = [];
                coroutine fn walk(extra: List<i32>) {
                    let mine = [extra, [4]];
                    for row in kept {
                        wait next;
                        print(row.length + mine.length);
                    }
                }
                export fn launch() {
                    handles.add(start walk([5]));
                    handles.add(start walk(kept[0]));
                }
                export fn cancel() {
                    for handle in handles { handle.cancel(); }
                }
                """));
        vm.call("cancelled", "launch");
        VmInvariants.check(vm);
        vm.advance(FRAME);
        VmInvariants.check(vm);

        vm.call("cancelled", "cancel");

        VmInvariants.check(vm);
        assertThat(printed).containsExactly("4", "4");
        assertThat(liveCoroutines(vm)).isZero();
    }

    @Test
    void aLocalReleasedBeforeASuspensionIsNoFrameVariable() {
        var frame = frameOf("""
                coroutine fn work() {
                    let scratch = [1, 2, 3];
                    let total = scratch[0] + scratch[2];
                    wait next;
                    print(total);
                }
                """);

        assertThat(frame.frame().intNames()).containsExactly("total");
        assertThat(frame.frame().referenceNames()).isEmpty();
    }

    @Test
    void theFrameOfASuspendingLoopHoldsItsCollectionItsCounterAndItsVariables() {
        var frame = frameOf("""
                coroutine fn visit(scores: Map<string, List<i32>>) {
                    for name, items in scores {
                        wait next;
                        print("${name} ${items.length}");
                    }
                }
                """);

        assertThat(frame.frame().intNames()).containsExactly("$index#1");
        assertThat(frame.frame().referenceNames()).containsExactly("scores", "$owned#1", "name", "items");
        assertThat(frame.frame().countedReferences()).containsExactly(0, 1, 3);
    }

    @Test
    void theBodyFingerprintChangesWithTheCoroutinesOwnCodeOnly() {
        var original = """
                fn other() -> i32 { return 1; }
                coroutine fn walk(steps: i32) {
                    var left = steps;
                    while left > 0 {
                        wait next;
                        left -= 1;
                    }
                }
                """;
        var reformatted = """
                // A comment, and another layout.
                fn other() -> i32 { return 2; }
                coroutine fn walk(steps: i32) {
                    var left = steps;
                    while left > 0 { wait next; left -= 1; }
                }
                """;
        var changed = original.replace("left -= 1;", "left -= 2;");
        var moreLive = original.replace("wait next;", "let half = left / 2;\n        wait next;\n        print(half);");

        var fingerprint = frameOf(original).fingerprint();

        assertThat(fingerprint).isNotZero();
        assertThat(frameOf(reformatted).fingerprint()).isEqualTo(fingerprint);
        assertThat(frameOf(changed).fingerprint()).isNotEqualTo(fingerprint);
        assertThat(frameOf(moreLive).fingerprint()).isNotEqualTo(fingerprint);
    }

    private static LinkageRequest.CoroutineSlot frameOf(String source) {
        var result = Compiler.compile(Source.of("frames.script", source), "frames", GlobalScope.EMPTY);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        return result.linkage().stream()
                .filter(LinkageRequest.CoroutineSlot.class::isInstance)
                .map(LinkageRequest.CoroutineSlot.class::cast)
                .findFirst()
                .orElseThrow();
    }

    private static int liveCoroutines(Vm vm) {
        return ApiAccess.factory().runtimeOf(vm).scheduler().liveCount();
    }
}
