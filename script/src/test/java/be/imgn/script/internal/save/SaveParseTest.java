package be.imgn.script.internal.save;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Engine;
import be.imgn.script.SaveFixtures;
import be.imgn.script.SavedVm;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/// Every save the writer writes parses (milestone 7 design 6), and parsing accepts what the writer would not
/// write but is well formed: longer varints, repeated strings, UTF-16 for Latin-1 text and NaNs of any bits, since
/// the reader checks what safety needs and does not police canonical bytes (design 4.10).
class SaveParseTest {

    @Test
    void anEmptyVmParses() {
        var save = Engine.builder().build().newVm(_ -> {}).save();

        var parsed = SavedVm.parse(save);

        assertThat(parsed.formatVersion()).isEqualTo(1);
        assertThat(parsed.moduleNames()).isEmpty();
    }

    @Test
    void everyKindOfValueParsesWithItsModulesInPositionOrder() {
        var parsed = SavedVm.parse(SaveDeterminismTest.everyKind().save());

        assertThat(parsed.formatVersion()).isEqualTo(1);
        assertThat(parsed.moduleNames()).containsExactly("first", "m");
    }

    @Test
    void sharedObjectsJavaObjectsAndSubscriptionsParse() {
        assertThat(SavedVm.parse(SaveDeterminismTest.filled(true).save()).moduleNames())
                .containsExactly("m");
    }

    @Test
    void deeplyNestedSumTypesParse() {
        var save =
                SaveDeterminismTest.vmOf(SaveDeterminismTest.nestedSums(1_000)).save();

        assertThat(SavedVm.parse(save).moduleNames()).containsExactly("m");
    }

    @Test
    void sharingNestedFortyTimesParses() {
        var vm = SaveDeterminismTest.vmOf("""
                struct Node { kids: List<Node> }
                var x = [Node { kids: [] }];
                for i in 0..40 {
                    x = [Node { kids: x }, Node { kids: x }];
                }
                """);

        assertThat(SavedVm.parse(vm.save()).moduleNames()).containsExactly("m");
    }

    @Test
    void mapsWithKeysOfEveryKeyTypeParse() {
        var vm = SaveDeterminismTest.vmOf("""
                enum Key { A, B(i32), C { s: string?, f: f32 } }
                struct Pair { a: i32, b: Option<bool> }
                var byEnum = [Key.A: 1, Key.B(2): 2, Key.B(3): 3, Key.C { s: null, f: 0.0 }: 4,
                    Key.C { s: "x", f: 0.0 }: 5, Key.C { s: null, f: -0.0 }: 6, Key.C { s: null, f: 0.0 / 0.0 }: 7];
                var byPair = [Pair { a: 1, b: None }: "a", Pair { a: 1, b: Some(true) }: "b",
                    Pair { a: 1, b: Some(false) }: "c"];
                var byText: Map<string?, i32> = [null: 0, "": 1, "a": 2];
                var byFloat = [0.0: 1, -0.0: 2, 1.0: 3];
                var byResult: Map<Result<i32, string>, bool> = [Ok(1): true, Err("1"): false];
                """);

        assertThat(SavedVm.parse(vm.save()).moduleNames()).containsExactly("m");
    }

    @Test
    void hostVariablesAndHostArraysParse() {
        var vm = Engine.builder()
                .declareClass(SaveFixtures.Item.class)
                .declareHostArray("speeds", ScriptType.F32)
                .saveHostArray("speeds")
                .build()
                .newVm(_ -> {});
        vm.hostArray("speeds").bind(2, new float[] {Float.NaN, 1.5f, 9f});
        vm.defineVariable("player.gold", ScriptType.I32, 12);
        vm.defineVariable("hero", ScriptType.of(SaveFixtures.Item.class), new SaveFixtures.Item(3));

        assertThat(SavedVm.parse(vm.save()).moduleNames()).isEmpty();
    }

    /// A varint longer than it needs, a string written again instead of referred back to, Latin-1 text in UTF-16
    /// and a NaN of other bits are well formed: the reader accepts them.
    @Test
    void nonCanonicalEncodingsAreAccepted() {
        var schema = new SaveBytes().hex("03 01 03 0c 00").hex("00 00 00 00");
        var modules = new SaveBytes()
                .paddedVarint(1, 3)
                .string("m")
                .paddedVarint(3, 5)
                .string("f")
                .u8(1)
                .paddedVarint(0, 2)
                .utf16("s")
                .u8(1, 1)
                .string("t")
                .u8(1, 2);
        var objects = new SaveBytes().u8(1, 0, 2, 0, 1).i32(0x7FC00001);
        var roots =
                new SaveBytes().i32(0xFFFFFFFF).string("m").paddedVarint(1, 4).u8(0);
        var save = new SaveFileBuilder()
                .section(SaveFormat.SECTION_SCHEMA, schema)
                .section(SaveFormat.SECTION_MODULES, modules)
                .section(SaveFormat.SECTION_OBJECTS, objects)
                .section(SaveFormat.SECTION_ROOTS, roots)
                .build();

        assertThat(SavedVm.parse(save).moduleNames()).containsExactly("m");
    }

    /// `parse` runs on any thread, while the VM that wrote the save runs (design 13.2).
    @Test
    void parseRunsOnAnotherThreadWhileTheVmRuns() throws Exception {
        var started = new CountDownLatch(1);
        var vm = Engine.builder()
                .defineFunction("started", Runnable.class, started::countDown)
                .build()
                .newVm(_ -> {});
        vm.load(Source.of("m.script", """
                var total = 0;
                export fn spin(n: i32) {
                    started();
                    for i in 0..n {
                        total += i % 7;
                    }
                }
                """));
        var save = vm.save();
        try (var executor = Executors.newSingleThreadExecutor()) {
            var running = executor.submit(() -> vm.call("m", "spin", 20_000_000));
            assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();

            var parsed = SavedVm.parse(save);

            assertThat(parsed.moduleNames()).containsExactly("m");
            running.get();
        }
    }
}
