package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.internal.compiler.GeneratedClass;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.provider.EnumSource;

/// Compilation of modules and snippets off the VM's thread against a snapshot (milestone 2 design 7, plan amendment 8).
@ParameterizedClass
@EnumSource(Metering.class)
class BackgroundCompilationTest {

    private static final int THREADS = 8;
    private static final int ROUNDS = 20;
    private static final int DEFINITIONS_DURING_COMPILATION = 2_000;

    private static final List<Source> SOURCES =
            List.of(Source.of("shop.script", """
                    var sales = 0;
                    fn sell(price: i32) {
                        character.current.gold += price;
                        sales += 1;
                    }
                    sell(rules.basePrice * 2);
                    print("${character.current.name} has ${character.current.gold} gold");
                    """), Source.of("physics.script", """
                    const doubled = gravity * 2.0;
                    fn fall(seconds: f32) -> f32 {
                        return doubled * seconds * seconds / 4.0;
                    }
                    print(fall(2.0));
                    """), Source.of("quests.script", """
                    if !questFlags.villageFound && character.current.level >= rules.minLevel {
                        questFlags.villageFound = true;
                    }
                    print(questFlags.villageFound);
                    """));

    private static final List<String> SNIPPETS = List.of(
            "character.current.gold >= rules.basePrice * 2",
            "let fall = gravity * 0.5; fall > 4.0 && !questFlags.villageFound",
            "character.current.level >= rules.minLevel && character.current.name != \"\"");

    private final Metering metering;

    BackgroundCompilationTest(Metering metering) {
        this.metering = metering;
    }

    @Test
    void concurrentCompilationsAgainstASnapshotProduceTheBytesOfASingleThreadedOne() throws Exception {
        var engine = metering.builder().build();
        var vm = engine.newVm(_ -> {});
        defineGlobals(vm);
        var snapshot = vm.definitions();
        var expected = new ArrayList<List<byte[]>>();
        for (var source : SOURCES) {
            expected.add(classBytes(engine.compile(source, snapshot)));
        }

        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(THREADS)) {
            var futures = new ArrayList<Future<List<List<byte[]>>>>();
            for (var thread = 0; thread < THREADS; thread++) {
                futures.add(executor.submit(() -> {
                    start.await();
                    var results = new ArrayList<List<byte[]>>();
                    for (var round = 0; round < ROUNDS; round++) {
                        for (var source : SOURCES) {
                            results.add(classBytes(engine.compile(source, snapshot)));
                        }
                    }
                    return results;
                }));
            }
            start.countDown();
            for (var index = 0; index < DEFINITIONS_DURING_COMPILATION; index++) {
                vm.defineVariable("unrelated.value" + index, ScriptType.I32, index);
                vm.defineConstant("unrelated.constant" + index, ScriptType.STRING, "c" + index);
            }

            for (var future : futures) {
                var results = result(future);
                assertThat(results).hasSize(ROUNDS * SOURCES.size());
                for (var index = 0; index < results.size(); index++) {
                    assertSameBytes(results.get(index), expected.get(index % SOURCES.size()));
                }
            }
        }
    }

    @Test
    void concurrentSnippetCompilationsThroughTheSharedCacheProduceTheBytesOfASingleThreadedOne() throws Exception {
        var expected = new ArrayList<List<byte[]>>();
        var referenceEngine = metering.builder().build();
        var referenceVm = referenceEngine.newVm(_ -> {});
        defineGlobals(referenceVm);
        for (var snippet : SNIPPETS) {
            expected.add(
                    classBytes(referenceEngine.compileSnippet(snippet, ScriptType.BOOL, referenceVm.definitions())));
        }
        // A cache smaller than the set of snippets keeps evicting them, so the threads compile and store concurrently
        // as well as find each other's results.
        var engine = metering.builder().snippetCacheCapacity(1).build();
        var vm = engine.newVm(_ -> {});
        defineGlobals(vm);
        var snapshot = vm.definitions();

        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(THREADS)) {
            var futures = new ArrayList<Future<List<List<byte[]>>>>();
            for (var thread = 0; thread < THREADS; thread++) {
                futures.add(executor.submit(() -> {
                    start.await();
                    var results = new ArrayList<List<byte[]>>();
                    for (var round = 0; round < ROUNDS; round++) {
                        for (var snippet : SNIPPETS) {
                            results.add(classBytes(engine.compileSnippet(snippet, ScriptType.BOOL, snapshot)));
                        }
                    }
                    return results;
                }));
            }
            start.countDown();
            for (var index = 0; index < DEFINITIONS_DURING_COMPILATION; index++) {
                vm.defineVariable("unrelated.value" + index, ScriptType.I32, index);
            }

            for (var future : futures) {
                var results = result(future);
                assertThat(results).hasSize(ROUNDS * SNIPPETS.size());
                for (var index = 0; index < results.size(); index++) {
                    assertSameBytes(results.get(index), expected.get(index % SNIPPETS.size()));
                }
            }
        }
    }

    @Test
    void theCompiledModulesInstallAndRunAfterTheUnrelatedDefinitions() {
        var engine = metering.builder().build();
        var printed = new ArrayList<String>();
        var vm = engine.newVm(printed::add);
        defineGlobals(vm);
        var snapshot = vm.definitions();
        var modules =
                SOURCES.stream().map(source -> engine.compile(source, snapshot)).toList();

        vm.defineVariable("unrelated.value", ScriptType.I32, 1);
        modules.forEach(vm::install);

        assertThat(printed).containsExactly("Aria has 18 gold", "19.6", "true");
    }

    /// An engine struct type is complete when the engine is built, and reached only through the engine's final
    /// fields: a compilation on another thread sees it as the calling thread does (milestone 4 design 9).
    @Test
    void aModuleUsingAnEngineStructCompilesToTheSameBytesOnABackgroundThread() throws Exception {
        var engine = metering.builder()
                .declareStruct(RecordMappingTest.Stats.class)
                .mapRecord(RecordMappingTest.Position.class, "vec3")
                .build();
        var snapshot = engine.newVm(_ -> {}).definitions();
        var source = Source.of("arena.script", """
                fn heal(stats: Stats, amount: i32) -> Stats {
                    return Stats { hp: stats.hp + amount, mana: stats.mana };
                }
                let healed = heal(Stats { hp: 1, mana: 2 }, 3);
                print(healed.hp);
                """);
        var expected = classBytes(engine.compile(source, snapshot));

        List<byte[]> actual;
        try (var executor = Executors.newSingleThreadExecutor()) {
            actual = executor.submit(() -> classBytes(engine.compile(source, snapshot)))
                    .get(1, TimeUnit.MINUTES);
        }

        assertSameBytes(actual, expected);
    }

    private static void defineGlobals(Vm vm) {
        vm.defineVariable("character.current.gold", ScriptType.I32, 10);
        vm.defineReadOnlyVariable("character.current.level", ScriptType.I32, 3);
        vm.defineVariable("character.current.name", ScriptType.STRING, "Aria");
        vm.defineVariable("questFlags.villageFound", ScriptType.BOOL, false);
        vm.defineConstant("rules.basePrice", ScriptType.I32, 4);
        vm.defineConstant("rules.minLevel", ScriptType.I32, 2);
        vm.defineConstant("gravity", ScriptType.F32, 9.8f);
    }

    private static List<List<byte[]>> result(Future<List<List<byte[]>>> future)
            throws InterruptedException, ExecutionException, TimeoutException {
        return future.get(1, TimeUnit.MINUTES);
    }

    private static List<byte[]> classBytes(CompiledModule module) {
        return module.compilationResult().classes().stream()
                .map(GeneratedClass::classBytes)
                .toList();
    }

    private static List<byte[]> classBytes(CompiledSnippet snippet) {
        return snippet.compilationResult().classes().stream()
                .map(GeneratedClass::classBytes)
                .toList();
    }

    private static void assertSameBytes(List<byte[]> actual, List<byte[]> expected) {
        assertThat(actual).hasSameSizeAs(expected);
        for (var index = 0; index < expected.size(); index++) {
            assertThat(actual.get(index)).isEqualTo(expected.get(index));
        }
    }
}
