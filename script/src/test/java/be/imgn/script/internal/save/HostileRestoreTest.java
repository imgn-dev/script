package be.imgn.script.internal.save;

import static be.imgn.script.internal.save.SaveParts.function;
import static be.imgn.script.internal.save.SaveParts.i32;
import static be.imgn.script.internal.save.SaveParts.list;
import static be.imgn.script.internal.save.SaveParts.module;
import static be.imgn.script.internal.save.SaveParts.namedFunction;
import static be.imgn.script.internal.save.SaveParts.opaqueClass;
import static be.imgn.script.internal.save.SaveParts.save;
import static be.imgn.script.internal.save.SaveParts.schema;
import static be.imgn.script.internal.save.SaveParts.struct;
import static be.imgn.script.internal.save.SaveParts.types;
import static be.imgn.script.internal.save.SaveParts.withRoots;
import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Engine;
import be.imgn.script.InvalidSaveException;
import be.imgn.script.Migration;
import be.imgn.script.Mismatch;
import be.imgn.script.Resolution;
import be.imgn.script.SaveFixtures;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.StateMismatchException;
import be.imgn.script.Vm;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/// Hand-written hostile saves that `parse` accepts and only `restore` refuses, since only the restoring engine
/// and code can tell (milestone 7 design 16.5, plan refinements 4 and 11), and the hostile saves `restore` must
/// bound: each restored under [RestoreOracle], within 2 seconds, the threshold of quadratic work.
class HostileRestoreTest {

    private static final Duration TIME_BOUND = Duration.ofSeconds(2);

    /// The parameters of the widest function type a save may hold (amendment 12).
    private static final int MAXIMUM_PARAMETERS = 253;

    /// Colliding string keys few enough to stay within the probe budget of their bytes.
    private static final int COLLIDING_KEYS = 64;

    /// The natural keys of one map: fewer than `HostileSaveTest` parses, since a restore builds them twice.
    private static final int NATURAL_KEYS = 1 << 14;

    private static RestoreOracle.Target target(String module) {
        return target(Engine.builder().build(), _ -> {}, module);
    }

    private static RestoreOracle.Target target(Engine engine, Consumer<Vm> host, String module) {
        return RestoreOracle.targetOf(engine, host, List.of(Source.of("m.script", module)));
    }

    private static RestoreOracle.Outcome restored(RestoreOracle.Target target, byte[] save, Migration migration) {
        assertThat(ParseOracle.parse(save)).as("the parse").isNull();
        var start = System.nanoTime();
        var outcome = RestoreOracle.restored(target, save, migration);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(TIME_BOUND);
        return outcome;
    }

    private static void assertRefused(
            RestoreOracle.Target target, byte[] save, Class<? extends RuntimeException> kind, String problem) {
        var failure = restored(target, save, RestoreOracle.FAIL_EVERYTHING).failure();
        assertThat(failure).isInstanceOf(kind);
        assertThat(failure).hasMessageContaining(problem);
    }

    private static Vm assertRestored(RestoreOracle.Target target, byte[] save, Migration migration) {
        var outcome = restored(target, save, migration);
        assertThat(outcome.failure()).as("the restore's failure").isNull();
        return outcome.vm();
    }

    /// A module variable `v0` of type `List<Marker>`, `Marker` a struct without fields, holding `count`
    /// elements.
    private static byte[] markers(int count) {
        var objects = new SaveBytes().u8(1, SaveFormat.OBJECT_LIST, 0, 0).varint(count);
        objects.raw(new byte[count]);
        return save(schema(types(list(1), struct("Marker"))), module(0), objects, new SaveBytes().u8(1, 0));
    }

    /// V4, R2-S1: a struct without fields must be one the restoring engine declares; its elements cost a byte
    /// each, so 2^32 − 1 of them never parse.
    @Test
    void aFieldlessStructTheEngineDoesNotDeclareIsInvalid() {
        assertRefused(
                target("var v0: List<i32> = [];"),
                markers(3),
                InvalidSaveException.class,
                "the struct 'Marker' has no fields, and the engine declares no struct of that name");
        ParseOracle.rejected(save(
                schema(types(list(1), struct("Marker"))),
                module(0),
                new SaveBytes().u8(1, SaveFormat.OBJECT_LIST, 0, 0).varint(0xFFFF_FFFFL),
                new SaveBytes().u8(1, 0)));
        var engine = Engine.builder().declareStruct(SaveFixtures.Marker.class).build();
        var vm = assertRestored(
                target(engine, _ -> {}, "var v0: List<Marker> = [];\nexport fn count() -> i32 { return v0.length; }"),
                markers(3),
                RestoreOracle.FAIL_EVERYTHING);

        assertThat(vm.call("m", "count")).isEqualTo(3);
    }

    /// An opaque type names a class by its binary name; the restore matches it by that name among the classes
    /// the engine's declarations reach, loads nothing (`SaveSandboxTest`), and finds no such type.
    @Test
    void anOpaqueTypeNamingARuntimeClassIsAMismatch() {
        var save = withRoots(types(list(1), opaqueClass("java.lang.Runtime")), new int[] {0}, new SaveBytes().u8(0));

        assertRefused(
                target("var v0: List<i32> = [1];"),
                save,
                StateMismatchException.class,
                "type 'java.lang.Runtime' is not in the current code");
        var vm = assertRestored(
                target("var other = 1;\nexport fn get() -> i32 { return other; }"), save, _ -> Resolution.drop());
        assertThat(vm.call("m", "get")).isEqualTo(1);
    }

    /// R2-S9: a saved host variable restored over a read-only one.
    @Test
    void aSavedHostVariableOverAReadOnlyOneIsAMismatch() {
        var engine = Engine.builder().build();
        var saving = engine.newVm(_ -> {});
        saving.defineVariable("player.gold", ScriptType.I32, 12);
        var save = saving.save();

        assertRefused(
                RestoreOracle.targetOf(
                        engine, vm -> vm.defineReadOnlyVariable("player.gold", ScriptType.I32, 1), List.of()),
                save,
                StateMismatchException.class,
                "host variable 'player.gold' of type 'i32' is now read-only");
    }

    /// The step-3 collision cases never parse (`HostileSaveTest`), so no restore meets them; colliding keys that
    /// do parse, and [#NATURAL_KEYS] natural keys, build their maps through the same budget (refinement 5).
    @Test
    void mapsOfCollidingAndOfManyKeysRestoreWithinTheBudget() {
        var target = target("var v0: Map<string, bool> = [:];\nexport fn count() -> i32 { return v0.length; }");
        var natural = new ArrayList<String>();
        for (var index = 0; index < NATURAL_KEYS; index++) {
            natural.add("key" + index);
        }

        var colliding = assertRestored(
                target, HostileSaveTest.stringKeyedMap(HostileSaveTest.collidingKeys(COLLIDING_KEYS, "")), _ -> {
                    throw new AssertionError("no mismatch");
                });
        var many = assertRestored(target, HostileSaveTest.stringKeyedMap(natural), RestoreOracle.FAIL_EVERYTHING);

        assertThat(colliding.call("m", "count")).isEqualTo(COLLIDING_KEYS);
        assertThat(many.call("m", "count")).isEqualTo(NATURAL_KEYS);
    }

    /// A function type of 253 parameters of a struct of two `i32` fields has 506 slots, more than any function
    /// of the restoring code can take: no code can declare a holder of that type, so its holders' types
    /// changed, and no value of it is ever bound, constant or unavailable.
    @Test
    void aFunctionTypeOfMoreSlotsThanTheLimitIsNeverBound() {
        var parameters = new int[MAXIMUM_PARAMETERS];
        Arrays.fill(parameters, 1);
        var schemaTypes = types(i32(), struct("m.P", 0, 0), function(-1, parameters), list(2));
        var functions = new SaveBytes().u8(1).append(namedFunction("m", "f", 2));
        var target = target("struct P { f0: i32, f1: i32 }\nvar v0 = 1;\nexport fn get() -> i32 { return v0; }");
        for (var flag : new int[] {1, 2}) {
            var objects = new SaveBytes()
                    .u8(1, SaveFormat.OBJECT_LIST, 3, 0)
                    .varint(1)
                    .u8(flag);
            var save = save(
                    schema(schemaTypes, functions, new SaveBytes().u8(0)),
                    module(3),
                    objects,
                    new SaveBytes().u8(1, 0));

            assertRefused(target, save, StateMismatchException.class, "variable 'v0' was of type 'List<fn(m.P");
            var vm = assertRestored(target, save, _ -> Resolution.reset());
            assertThat(vm.call("m", "get")).isEqualTo(1);
        }
        var empty = withRoots(schemaTypes, new int[] {3}, new SaveBytes().u8(0));
        var dropped = assertRestored(
                target("struct P { f0: i32, f1: i32 }\nvar v1 = 1;\nexport fn get() -> i32 { return v1; }"),
                empty,
                _ -> Resolution.drop());
        assertThat(dropped.call("m", "get")).isEqualTo(1);
    }

    /// A saved host array without columns at the maximum length claims no memory: its length is checked against
    /// the arrays the host bound before anything is built, and one within them keeps the host's contents.
    @Test
    void aHostArrayWithoutColumnsAtTheMaximumLengthIsRefusedBeforeAnyAllocation() {
        var engine = Engine.builder()
                .declareHostArray("h", ScriptType.I32)
                .saveHostArray("h")
                .build();
        var target = RestoreOracle.targetOf(engine, vm -> vm.hostArray("h").bind(4, new int[] {5, 6, 7, 8}), List.of());
        var widest = hostArrayWithoutColumns(ColumnStorage.maximumLength());

        assertRefused(
                target,
                widest,
                StateMismatchException.class,
                "host array 'h': it is bound to arrays of 4 elements, fewer than the " + ColumnStorage.maximumLength()
                        + " saved");
        var dropped = assertRestored(
                target,
                widest,
                mismatch -> mismatch instanceof Mismatch.HostArrayMismatch ? Resolution.drop() : Resolution.fail());
        var shorter = assertRestored(target, hostArrayWithoutColumns(3), RestoreOracle.FAIL_EVERYTHING);

        assertThat(dropped.hostArray("h").length()).isEqualTo(4);
        assertThat(shorter.hostArray("h").length()).isEqualTo(3);
        assertThat(shorter.evaluate("h[2]")).isEqualTo(7);
    }

    private static byte[] hostArrayWithoutColumns(int length) {
        return new SaveFileBuilder()
                .section(
                        SaveFormat.SECTION_HOST_ARRAYS,
                        new SaveBytes().u8(1).string("h").varint(length).u8(0))
                .build();
    }
}
