package be.imgn.script.internal.save;

import static be.imgn.script.internal.save.SaveParts.function;
import static be.imgn.script.internal.save.SaveParts.i32;
import static be.imgn.script.internal.save.SaveParts.lambda;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.Engine;
import be.imgn.script.InvalidSaveException;
import be.imgn.script.Migration;
import be.imgn.script.Mismatch;
import be.imgn.script.Resolution;
import be.imgn.script.ResourceLimits;
import be.imgn.script.SaveFixtures;
import be.imgn.script.SavedVm;
import be.imgn.script.ScriptTrap;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.StateMismatchException;
import be.imgn.script.TrapKind;
import be.imgn.script.Vm;
import be.imgn.script.internal.runtime.VmInvariants;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/// Hand-written hostile saves that `parse` accepts and only `restore` refuses, since only the restoring engine
/// and code can tell (milestone 7 design 16.5, plan refinements 4 and 11), and the hostile saves `restore` must
/// bound: each restored under [RestoreOracle], within work linear in its bytes ([WorkMeter]). The timeout only
/// guards against a hang.
@Timeout(60)
class HostileRestoreTest {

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
        return WorkMeter.measure(save.length, () -> RestoreOracle.restored(target, save, migration))
                .result();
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
        var gone = assertRestored(
                target("var v0: List<i32> = [1];\nexport fn get() -> i32 { return v0.length; }"),
                save,
                mismatch -> mismatch instanceof Mismatch.TypeMissing ? Resolution.drop() : Resolution.reset());
        assertThat(gone.call("m", "get")).isEqualTo(1);
        var unanswered = restored(
                        target("var v0: List<i32> = [1];"),
                        save,
                        mismatch -> mismatch instanceof Mismatch.TypeMissing ? Resolution.drop() : Resolution.fail())
                .failure();
        assertThat(unanswered)
                .isInstanceOf(StateMismatchException.class)
                .hasMessageContaining(
                        "module 'm': variable 'v0' was of type 'List<java.lang.Runtime>' and is now of type "
                                + "'List<i32>'");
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

    /// A save of one module variable `v0` of type `fn(i32)`, holding the installation constant of the single
    /// function `entry` describes, whose type is entry 1.
    private static byte[] holdingConstant(SaveBytes entry) {
        var schemaTypes = types(i32(), function(-1, 0));
        var functions = new SaveBytes().u8(1).append(entry);
        return save(
                schema(schemaTypes, functions, new SaveBytes().u8(0)),
                module(1),
                new SaveBytes().u8(0),
                new SaveBytes()
                        .varint((0L << SaveFormat.REFERENCE_FLAG_BITS) | SaveFormat.REFERENCE_CONSTANT)
                        .u8(0));
    }

    /// No value denotes a declared handler or the module initialiser, though a forged save may say so: each is
    /// a missing function, which `unavailable` resolves (milestone 7 design B1, B2).
    @Test
    void aValueOfAHandlerOrOfTheModuleInitialiserIsAMissingFunction() {
        var engine = Engine.builder().declareEvent("tick", ScriptType.I32).build();
        var target = target(engine, _ -> {}, """
                fn noop(n: i32) {}
                on tick(n: i32) {}
                var v0: fn(i32) = noop;
                export fn call() { v0(1); }
                """);
        var handler = new SaveBytes()
                .u8(SaveFormat.FUNCTION_HANDLER)
                .string("m")
                .string("on tick")
                .u8(0, 1)
                .i64(0)
                .varint(1)
                .i64(0);
        var initialiser = namedFunction("m", "<module initialiser>", 1);

        assertRefused(
                target,
                holdingConstant(handler),
                StateMismatchException.class,
                "function 'm.on tick' of type 'fn(i32)' is not in the current code, held at 'm.v0'");
        assertRefused(
                target,
                holdingConstant(initialiser),
                StateMismatchException.class,
                "function 'm.<module initialiser>' of type 'fn(i32)' is not in the current code, held at 'm.v0'");
        for (var entry : List.of(handler, initialiser)) {
            var vm = assertRestored(target, holdingConstant(entry), _ -> Resolution.unavailable());
            assertThatThrownBy(() -> vm.call("m", "call"))
                    .isInstanceOfSatisfying(
                            ScriptTrap.class, trap -> assertThat(trap.kind()).isEqualTo(TrapKind.FUNCTION_UNAVAILABLE));
        }
    }

    /// A forged enclosing chain and fingerprint name a lambda of another function: it binds only to a lambda of
    /// that function of the same type and captures, a substitution the migration is asked about (B2, B7).
    @Test
    void aForgedEnclosingChainBindsOnlyToALambdaOfTheSameTypeAndCaptures() {
        var target = target("""
                fn other() -> fn(i32) { return fn(n: i32) { print("other ${n}"); }; }
                fn wide() -> fn(f32) { return fn(n: f32) {}; }
                var v0: fn(i32) = other();
                """);
        var schemaTypes = types(i32(), function(-1, 0), function(1));
        var save = save(
                schema(
                        schemaTypes,
                        new SaveBytes()
                                .u8(2)
                                .append(namedFunction("m", "other", 2))
                                .append(lambda("m", 0, 1)),
                        new SaveBytes().u8(0)),
                module(1),
                new SaveBytes().u8(0),
                new SaveBytes()
                        .varint((1L << SaveFormat.REFERENCE_FLAG_BITS) | SaveFormat.REFERENCE_CONSTANT)
                        .u8(0));

        assertRefused(
                target,
                save,
                StateMismatchException.class,
                "lambda 'm.other.<lambda>#0' is bound to the edited lambda 'm.other.<lambda>#1'");
        var outcome = restored(target, save, Migration.DEFAULT);
        assertThat(outcome.failure()).isNull();
    }

    private static byte[] hostArrayWithoutColumns(int length) {
        return new SaveFileBuilder()
                .section(
                        SaveFormat.SECTION_HOST_ARRAYS,
                        new SaveBytes().u8(1).string("h").varint(length).u8(0))
                .build();
    }

    // Coroutines (milestone 10 design 6.3): a frame description must equal the current function's when the
    // fingerprints match, and a module may not have started more live coroutines than its cap.

    @Test
    void aMatchingFingerprintWithAnotherFrameIsRejected() {
        var parts = CoroutineSaves.parts();
        var target = RestoreOracle.targetOf(CoroutineSaves.ENGINE, _ -> {}, List.of(CoroutineSaves.source()));
        assertThat(restored(target, parts.save(), RestoreOracle.FAIL_EVERYTHING).failure())
                .isNull();
        var plain = parts.description("plain");
        var plainState = plain.states().getFirst();
        var twice = parts.description("twice");
        var walk = parts.description("walk");
        var counter = walk.counter();
        var owner = parts.description("owner");
        var ownerState = owner.states().getFirst();
        var ownerEntry = parts.entry("owner");
        var other = parts.entry("other");
        var string = parts.schema().types().indexOf(new SavedType.Simple(SaveFormat.TYPE_STRING));
        // The first owner joins `other` instead, the second ends: no owned join names a child of another callee.
        var calleeChanged = new ArrayList<>(parts.entries());
        calleeChanged.set(ownerEntry, parts.entries().get(ownerEntry).withJoin(other, 1));
        var secondOwner = parts.entry("owner", 1);
        calleeChanged.set(secondOwner, parts.entries().get(secondOwner).withStatus(SaveFormat.COROUTINE_ENDED));
        var anotherFrame = List.of(
                parts.withDescription(
                        "plain",
                        plain.withState(
                                0,
                                new CoroutineSaves.State(
                                        SaveFormat.FORM_SECONDS, plainState.callee(), plainState.live()))),
                parts.withDescriptionAndEntries(
                        "owner",
                        owner.withState(
                                0,
                                new CoroutineSaves.State(
                                        ownerState.form(), parts.function("other"), ownerState.live())),
                        calleeChanged),
                parts.withDescription(
                        "walk",
                        walk.withVariable(counter, walk.variables().get(counter).withRole(0, -1))),
                parts.withDescription(
                        "twice", twice.withStates(List.of(twice.states().getFirst()))),
                parts.withDescription(
                        "twice",
                        twice.withState(
                                1,
                                new CoroutineSaves.State(
                                        SaveFormat.FORM_NEXT,
                                        -1,
                                        twice.states().getFirst().live()))),
                parts.withDescription(
                        "twice", twice.withVariable(1, twice.variables().get(1).withType(string))));
        for (var save : anotherFrame) {
            assertRefused(target, save, InvalidSaveException.class, "has the current fingerprint but another frame");
        }
    }

    @Test
    void aModuleThatStartedMoreLiveCoroutinesThanItsCapIsRefused() {
        var parts = CoroutineSaves.parts();
        var metered = Engine.builder().metering(true).build();
        var vm = metered.newVm(_ -> {});
        vm.setLimits(ResourceLimits.DEFAULT.withMaxCoroutines(3));
        var modules = metered.compileAll(List.of(CoroutineSaves.source()), vm.definitions());

        assertThatThrownBy(() -> vm.restore(SavedVm.parse(parts.save()), modules))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("the save's module 'm' started " + parts.entries().size()
                        + " live coroutines, more than maxCoroutines 3");
        VmInvariants.check(vm);

        vm.setLimits(ResourceLimits.DEFAULT.withMaxCoroutines(parts.entries().size()));
        vm.restore(SavedVm.parse(parts.save()), modules);
        VmInvariants.check(vm);
    }

    /// Module names are matched by their text alone: a saved name that no module of the current code has, whatever
    /// it holds (empty, dotted like a path, absolute, very long), is a `ModuleMissing`, never a class, a file or a
    /// path looked up.
    @Test
    void oddModuleNamesAreMissingModules() {
        var names = List.of("", "a..b", "../x", "/srv/x", "C:\\x", "monsters.skeleton", "x".repeat(10_000) + ".y", "m");
        var modules = new SaveBytes().u8(names.size());
        names.forEach(name -> modules.string(name).varint(0));
        var save = save(schema(types()), modules, new SaveBytes().u8(0), new SaveBytes().u8(0));
        var target = target("var kept = 1;\nexport fn get() -> i32 { return kept; }");

        assertThat(SavedVm.parse(save).moduleNames()).isEqualTo(names);
        assertRefused(
                target, save, StateMismatchException.class, "module 'monsters.skeleton' is not in the current code");
        var missing = new ArrayList<String>();
        var vm = assertRestored(target, save, mismatch -> {
            if (mismatch instanceof Mismatch.ModuleMissing(var module)) {
                missing.add(module);
            }
            return Resolution.drop();
        });

        assertThat(missing).isEqualTo(names.subList(0, names.size() - 1));
        assertThat(vm.call("m", "get")).isEqualTo(1);
        assertThat(SavedVm.parse(vm.save()).moduleNames()).containsExactly("m");
    }
}
