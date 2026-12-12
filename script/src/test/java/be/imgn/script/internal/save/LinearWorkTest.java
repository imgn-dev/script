package be.imgn.script.internal.save;

import static be.imgn.script.internal.save.SaveParts.function;
import static be.imgn.script.internal.save.SaveParts.i32;
import static be.imgn.script.internal.save.SaveParts.list;
import static be.imgn.script.internal.save.SaveParts.map;
import static be.imgn.script.internal.save.SaveParts.namedFunction;
import static be.imgn.script.internal.save.SaveParts.opaqueClass;
import static be.imgn.script.internal.save.SaveParts.save;
import static be.imgn.script.internal.save.SaveParts.schema;
import static be.imgn.script.internal.save.SaveParts.types;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.CompilationException;
import be.imgn.script.Engine;
import be.imgn.script.InvalidSaveException;
import be.imgn.script.Migration;
import be.imgn.script.Mismatch;
import be.imgn.script.Resolution;
import be.imgn.script.SavedVm;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.StateMismatchException;
import be.imgn.script.internal.layout.Limits;
import be.imgn.script.internal.runtime.VmInvariants;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.IntFunction;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/// The work of `parse`, `restore` and `reload` is linear in the save (milestone 7 design 5.13 "Bounded cost",
/// V2): each case builds a save of a shape whose size grows with `n`, at [#SMALL] and at four times as much, and
/// checks that the work [WorkMeter] counts, each loop the save controls and each character a name or a path
/// copies, stays within the meter's bound and grows at most four times. Long names referenced many times, deep
/// lambda chains, deep objects through each kind of container, many variants, many mismatches, and many entries
/// with nothing behind them. The sizes are small: the counted work is the assertion, and the timeout only guards
/// against a hang.
@Timeout(60)
class LinearWorkTest {

    /// The `n` of the smaller save of each case.
    private static final int SMALL = 256;

    /// How much larger the larger save of each case is.
    private static final int SCALE = 4;

    /// How much more than [#SCALE] times the cost may grow, in eighths: identifiers grow by a character as the
    /// counts do, and varints by a byte. A quadratic cost grows [#SCALE] times more.
    private static final long TOLERANCE = 9;

    /// The `n` of the smaller save of the case of subscriptions: enough that the registry's copies would show.
    private static final int SUBSCRIPTIONS = 1_024;

    /// The `n` of the smaller save of the cases of variants: four times as many is the most a sum type has.
    private static final int VARIANTS = 64;

    /// The units of work a byte of a case's save may cost: the meter's bound, a guard against a runaway walk.
    /// Where every few bytes are a mismatch, each mismatch's texts, cut at 200 characters, cost a few hundred
    /// units; the assertion is the growth of the work with the size.
    private static final long UNITS_PER_BYTE = 64;

    /// The fixed work and allocation besides the save's bytes that a case may add when it grows.
    private static final long WORK_SLACK = 64;

    private static final long ALLOCATION_SLACK = 64 * 1024;

    /// Modules that build a value nested `n` deep through one kind of container each, from a script.
    private static final List<String> DEEP_STATE = List.of("""
            struct Node { kids: List<Node>, f: fn() }
            fn g() {}
            var held: List<Node> = [];
            export fn build(n: i32) {
                var l: List<Node> = [];
                for i in 0..n { l = [Node { kids: l, f: g }]; }
                held = l;
            }
            """, """
            struct Node { kids: Array<Node> }
            var held: Array<Node> = [];
            export fn build(n: i32) {
                var a: Array<Node> = [];
                for i in 0..n { a = [Node { kids: a }]; }
                held = a;
            }
            """, """
            struct Node { kids: Map<i32, Node> }
            var held: Map<i32, Node> = [:];
            export fn build(n: i32) {
                var m: Map<i32, Node> = [:];
                for i in 0..n { m = [i: Node { kids: m }]; }
                held = m;
            }
            """, """
            struct Node { next: List<Option<Node>> }
            var held: Option<Node> = None;
            export fn build(n: i32) {
                var o: Option<Node> = None;
                for i in 0..n { o = Some(Node { next: [o] }); }
                held = o;
            }
            """, """
            var held: fn() -> i32 = fn() => 0;
            export fn build(n: i32) {
                var f: fn() -> i32 = fn() => 0;
                for i in 0..n { let g = f; f = fn() => g() + 1; }
                held = f;
            }
            """);

    /// Returns the cost of `action` on the save `save`, its work within [#UNITS_PER_BYTE] units a byte.
    private static Cost costOf(byte[] save, Runnable action) {
        var before = AllocationMeter.allocatedBytes();
        var work = WorkMeter.measure(save.length, UNITS_PER_BYTE, () -> {
                    action.run();
                    return null;
                })
                .work();
        return new Cost(work, AllocationMeter.allocatedBytes() - before);
    }

    /// Checks that the cost of a case at `n` = `base` grows at most [#SCALE] times at `n` = [#SCALE] × `base`, in
    /// work and in allocation.
    private static void assertLinear(int base, IntFunction<Cost> costOfSize) {
        var small = costOfSize.apply(base);
        var large = costOfSize.apply(SCALE * base);
        assertThat(large.work())
                .as("the work at %d times the size, %d at the size", SCALE, small.work())
                .isLessThanOrEqualTo(SCALE * small.work() * TOLERANCE / 8 + WORK_SLACK);
        assertThat(large.allocated())
                .as("the bytes allocated at %d times the size, %d at the size", SCALE, small.allocated())
                .isLessThanOrEqualTo(SCALE * small.allocated() * TOLERANCE / 8 + ALLOCATION_SLACK);
    }

    private static void assertLinear(IntFunction<Cost> costOfSize) {
        assertLinear(SMALL, costOfSize);
    }

    /// Returns the cost of parsing `save`, which must be rejected with a message containing `problem`.
    private static Cost rejectedCost(byte[] save, String problem) {
        return costOf(save, () -> assertThat(ParseOracle.rejected(save)).hasMessageContaining(problem));
    }

    /// Returns the cost of parsing `save` and restoring it into a new VM of `target` under `migration`; the
    /// restore fails with an exception of `failure`, or succeeds if it is `null`, the VM's invariants kept.
    private static Cost restoredCost(
            RestoreOracle.Target target,
            byte[] save,
            Migration migration,
            @Nullable Class<? extends RuntimeException> failure) {
        var vm = target.newVm();
        var thrown = new ArrayList<RuntimeException>();
        var cost = costOf(save, () -> {
            try {
                vm.restore(SavedVm.parse(save), target.modules(), migration);
            } catch (InvalidSaveException | StateMismatchException exception) {
                thrown.add(exception);
            }
        });
        if (failure == null) {
            assertThat(thrown).as("the restore's failure").isEmpty();
            VmInvariants.check(vm);
        } else {
            assertThat(thrown).singleElement().isInstanceOf(failure);
        }
        return cost;
    }

    /// Returns the exception restoring `save` into a new VM of `target` throws, under a migration that fails
    /// every mismatch.
    private static RuntimeException failureOf(RestoreOracle.Target target, byte[] save) {
        var vm = target.newVm();
        try {
            vm.restore(SavedVm.parse(save), target.modules(), RestoreOracle.FAIL_EVERYTHING);
        } catch (InvalidSaveException | StateMismatchException exception) {
            return exception;
        }
        throw new AssertionError("the restore succeeded");
    }

    private static RestoreOracle.Target target(String module) {
        return RestoreOracle.targetOf(Engine.builder().build(), _ -> {}, List.of(Source.of("m.script", module)));
    }

    /// The name of `n` characters that the names of a case share, ending with `last`.
    private static String longName(int n, char last) {
        return "x".repeat(n - 1) + last;
    }

    // Long names referenced many times, in each table whose names must be distinct (finding 1).

    /// `count` names alternating between two long names, the first two new strings, then back-references to
    /// the strings `first` and `first + 1`: the third name repeats the first.
    private static void alternatingNames(SaveBytes bytes, int first, int n, int count, Runnable afterName) {
        bytes.string(longName(n, 'a'));
        afterName.run();
        bytes.string(longName(n, 'b'));
        afterName.run();
        for (var index = 2; index < count; index++) {
            bytes.backReference(first + index % 2);
            afterName.run();
        }
    }

    @Test
    void repeatedFieldsVariantsAndTypeNamesAreFoundInLinearWork() {
        assertLinear(n -> {
            var struct =
                    new SaveBytes().u8(SaveFormat.TYPE_STRUCT).string("m.S").varint(n);
            alternatingNames(struct, 1, n, n, () -> struct.varint(1));
            return rejectedCost(
                    save(
                            schema(types(struct, i32())),
                            SaveParts.module(),
                            new SaveBytes().u8(0),
                            new SaveBytes().u8(0)),
                    "appears twice in m.S");
        });
        assertLinear(VARIANTS, n -> {
            var sum = new SaveBytes().u8(SaveFormat.TYPE_SUM).string("m.S").varint(n);
            alternatingNames(sum, 1, n, n, () -> sum.u8(SaveFormat.VARIANT_UNIT));
            return rejectedCost(
                    save(schema(types(sum)), SaveParts.module(), new SaveBytes().u8(0), new SaveBytes().u8(0)),
                    "the variant '");
        });
        assertLinear(n -> {
            var structs = new SaveBytes().varint(n + 1L).append(i32());
            for (var index = 0; index < n; index++) {
                structs.u8(SaveFormat.TYPE_STRUCT);
                if (index < 2) {
                    structs.string(longName(n, index == 0 ? 'a' : 'b'));
                } else {
                    structs.backReference(index % 2);
                }
                structs.varint(1);
                if (index == 0) {
                    structs.string("f");
                } else {
                    structs.backReference(1);
                }
                structs.varint(0);
            }
            return rejectedCost(
                    save(schema(structs), SaveParts.module(), new SaveBytes().u8(0), new SaveBytes().u8(0)),
                    "appears twice in the type table");
        });
    }

    /// The meter cannot see a comparison of names, which the JDK makes: a check that sorted the names with
    /// `compareTo` would cost the names' length at each of the 100,000 references to two names of a million
    /// characters each, far beyond the timeout (plan amendment 139). The check meets the third name, a repeat, as
    /// the same object.
    @Test
    @Timeout(10)
    void namesAreToldApartWithoutComparingTheirCharacters() {
        var count = 100_000;
        var struct = new SaveBytes().u8(SaveFormat.TYPE_STRUCT).string("m.S").varint(count);
        alternatingNames(struct, 1, 1_000_000, count, () -> struct.varint(1));
        var save = save(schema(types(struct, i32())), SaveParts.module(), new SaveBytes().u8(0), new SaveBytes().u8(0));

        assertThat(ParseOracle.rejected(save).getMessage()).contains("appears twice in m.S");
    }

    @Test
    void repeatedCapturesVariablesAndHostVariablesAreFoundInLinearWork() {
        assertLinear(n -> {
            var lambda = new SaveBytes()
                    .u8(SaveFormat.FUNCTION_LAMBDA)
                    .backReference(0)
                    .string("<lambda>")
                    .varint(1)
                    .u8(0)
                    .i64(0x1234)
                    .varint(1)
                    .varint(n);
            alternatingNames(lambda, 3, n, n, () -> lambda.varint(0));
            var functions =
                    new SaveBytes().varint(2).append(namedFunction("m", "f", 1)).append(lambda);
            return rejectedCost(
                    save(
                            schema(types(i32(), function(-1)), functions, new SaveBytes().varint(0)),
                            SaveParts.module(),
                            new SaveBytes().u8(0),
                            new SaveBytes().u8(0)),
                    "the capture '");
        });
        assertLinear(n -> {
            var modules = new SaveBytes().u8(1).string("m").varint(n);
            alternatingNames(modules, 1, n, n, () -> modules.u8(1).varint(0));
            return rejectedCost(
                    save(schema(types(i32())), modules, new SaveBytes().u8(0), new SaveBytes().u8(0)), "appears twice");
        });
        assertLinear(n -> {
            var host = new SaveBytes().varint(n);
            alternatingNames(host, 1, n, n, () -> host.varint(0).u8(0));
            var bytes = new SaveFileBuilder()
                    .section(SaveFormat.SECTION_SCHEMA, schema(types(opaqueClass("java.lang.Object"))))
                    .section(SaveFormat.SECTION_HOST, host)
                    .build();
            return rejectedCost(bytes, "appears twice");
        });
    }

    // Long names copied per entry (findings 2 and 3).

    /// `n` host variables of one Java type whose binary name is `5n` characters, which a VM without them lacks.
    private static byte[] hostVariablesOfALongTypeName(int n) {
        var host = new SaveBytes().varint(n);
        for (var index = 0; index < n; index++) {
            host.string("h" + index).varint(0).u8(0);
        }
        return new SaveFileBuilder()
                .section(SaveFormat.SECTION_SCHEMA, schema(types(opaqueClass("a".repeat(5 * n)))))
                .section(SaveFormat.SECTION_HOST, host)
                .build();
    }

    @Test
    void missingHostVariablesOfALongTypeNameCostLinearWork() {
        var target = RestoreOracle.emptyTarget();
        assertLinear(n -> restoredCost(
                target, hostVariablesOfALongTypeName(n), RestoreOracle.FAIL_EVERYTHING, StateMismatchException.class));
        assertLinear(n -> restoredCost(target, hostVariablesOfALongTypeName(n), _ -> Resolution.drop(), null));
    }

    /// `n` lists of one element of a sum type whose only variant has a name of `5n` characters, in a list held by
    /// a variable of the module `m`.
    private static byte[] listsOfALongVariant(int n) {
        var sum = new SaveBytes()
                .u8(SaveFormat.TYPE_SUM)
                .string("m.S")
                .varint(1)
                .string("V".repeat(5 * n))
                .u8(SaveFormat.VARIANT_POSITIONAL)
                .varint(1)
                .varint(3);
        var objects = new SaveBytes().varint(n + 1L);
        for (var index = 0; index < n; index++) {
            objects.u8(SaveFormat.OBJECT_LIST).varint(1).u8(0).varint(1).u8(0).i32(index);
        }
        objects.u8(SaveFormat.OBJECT_LIST).varint(0).u8(0).varint(n);
        for (var index = 0; index < n; index++) {
            objects.varint(index + 1L);
        }
        return save(
                schema(types(list(1), list(2), sum, i32())),
                SaveParts.module(0),
                objects,
                new SaveBytes().varint(n + 1L).u8(0));
    }

    @Test
    void manyValuesOfALongVariantCostLinearWork() {
        var target = RestoreOracle.emptyTarget();
        assertLinear(n -> restoredCost(
                target, listsOfALongVariant(n), RestoreOracle.FAIL_EVERYTHING, StateMismatchException.class));
    }

    /// A sum type of `n` variants, each positional with one `i32`, and a list of `4n` values selecting them in
    /// turn, held by a variable of the module `m`.
    private static byte[] wideSum(int n) {
        var variants = new int[n];
        Arrays.fill(variants, 2);
        var objects = new SaveBytes()
                .varint(1)
                .u8(SaveFormat.OBJECT_LIST)
                .varint(0)
                .u8(0)
                .varint(4L * n);
        for (var index = 0; index < 4 * n; index++) {
            objects.u8(index % n);
        }
        for (var variant = 0; variant < n; variant++) {
            for (var round = 0; round < 4; round++) {
                objects.i32(variant + round * n);
            }
        }
        return save(
                schema(types(list(1), SaveParts.sum("m.S", variants), i32())),
                SaveParts.module(0),
                objects,
                new SaveBytes().varint(1).u8(0));
    }

    @Test
    void aWideSumSelectedInTurnCostsLinearWork() {
        var target = RestoreOracle.emptyTarget();
        assertLinear(
                VARIANTS,
                n -> restoredCost(target, wideSum(n), RestoreOracle.FAIL_EVERYTHING, StateMismatchException.class));
        assertLinear(VARIANTS, n -> restoredCost(target, wideSum(n), _ -> Resolution.drop(), null));
    }

    // Lambda chains (finding 4).

    /// A save of `count` lambdas of the function `m.f`, each enclosing the next if `chained`, else each in `f`;
    /// each held by the list of the variable `v0` of the module `m`.
    private static byte[] lambdas(int count, boolean chained) {
        var functions = new SaveBytes().varint(count + 1L).append(namedFunction("m", "f", 1));
        for (var index = 1; index <= count; index++) {
            functions.u8(SaveFormat.FUNCTION_LAMBDA).backReference(0);
            if (index == 1) {
                functions.string("<lambda>");
            } else {
                functions.backReference(2);
            }
            functions.varint(chained ? index : 1).u8(0).i64(0x1234).varint(1).varint(0);
        }
        var objects = new SaveBytes()
                .varint(1)
                .u8(SaveFormat.OBJECT_LIST)
                .varint(0)
                .u8(0)
                .varint(count);
        for (var index = 1; index <= count; index++) {
            objects.varint(((long) index << 2) | 1);
        }
        return new SaveFileBuilder()
                .section(
                        SaveFormat.SECTION_SCHEMA,
                        schema(types(list(1), function(-1)), functions, new SaveBytes().varint(0)))
                .section(
                        SaveFormat.SECTION_MODULES,
                        new SaveBytes()
                                .u8(1)
                                .backReference(0)
                                .varint(1)
                                .string("v0")
                                .u8(1)
                                .varint(0))
                .section(SaveFormat.SECTION_OBJECTS, objects)
                .section(SaveFormat.SECTION_ROOTS, new SaveBytes().varint(1).u8(0))
                .build();
    }

    /// V3: a lambda's enclosing chain is at most [Limits#MAX_SOURCE_NESTING] lambdas deep, the parser's own
    /// limit, so that binding and naming a function cost a bounded walk.
    @Test
    void aLambdaChainDeeperThanTheParserNestsIsInvalid() {
        var deepest = lambdas(Limits.MAX_SOURCE_NESTING, true);
        assertThat(ParseOracle.parse(deepest)).isNull();
        rejectedCost(
                lambdas(Limits.MAX_SOURCE_NESTING + 1, true), "lambdas nest 257 deep; the parser nests at most 256");
        var target = target("var v0: List<fn()> = [];\nfn f() { var g = fn() {}; }");
        var vm = target.newVm();
        assertThatThrownBy(() -> vm.restore(SavedVm.parse(deepest), target.modules(), RestoreOracle.FAIL_EVERYTHING))
                .isInstanceOf(StateMismatchException.class)
                .extracting(Throwable::getMessage)
                .asString()
                .hasSizeLessThan(4_000);
        restoredCost(target, deepest, RestoreOracle.FAIL_EVERYTHING, StateMismatchException.class);
        assertLinear(n ->
                restoredCost(target, lambdas(n, false), RestoreOracle.FAIL_EVERYTHING, StateMismatchException.class));
    }

    /// A chain of lambdas a script writes saves and restores; the parser refuses a chain of
    /// [Limits#MAX_SOURCE_NESTING] lambdas (`E0105`), so a save from any script meets V3.
    @Test
    void aChainOfLambdasAScriptWritesRestores() {
        var engine = Engine.builder().build();
        var depth = 32;
        var source = chainSource(depth);
        var vm = engine.newVm(_ -> {});
        vm.loadAll(List.of(source));
        for (var level = 1; level < depth; level++) {
            vm.call("m", "step");
        }
        assertThat(vm.call("m", "reached")).isEqualTo(depth);
        var save = vm.save();
        var target = engine.newVm(_ -> {});

        target.restore(SavedVm.parse(save), engine.compileAll(List.of(source), target.definitions()));

        assertThat(target.call("m", "reached")).isEqualTo(depth);
        assertThatThrownBy(() -> engine.compileAll(
                        List.of(chainSource(Limits.MAX_SOURCE_NESTING)),
                        engine.newVm(_ -> {}).definitions()))
                .isInstanceOf(CompilationException.class)
                .hasMessageContaining("E0105");
    }

    /// A module whose variable `held` holds the lambda of nesting `1`; each call of `step` makes it hold the
    /// lambda nested in it, up to `depth`.
    private static Source chainSource(int depth) {
        var body = new StringBuilder("held = fn() { level = ").append(depth).append("; };");
        for (var level = depth - 1; level >= 1; level--) {
            body = new StringBuilder("held = fn() { level = ")
                    .append(level)
                    .append("; ")
                    .append(body)
                    .append(" };");
        }
        return Source.of(
                "m.script",
                "var level = 0;\nvar held: fn() = fn() {};\nfn begin() { " + body + " }\n"
                        + "var started = init();\nfn init() -> bool { begin(); held(); return true; }\n"
                        + "export fn step() { held(); }\nexport fn reached() -> i32 { return level; }");
    }

    // Deep objects (finding 5).

    /// A chain of `n` lists through `struct Node { kids: List<Node>, f: fn() }`, a named function at the
    /// bottom.
    private static byte[] deepNodes(int n) {
        var node = new SaveBytes()
                .u8(SaveFormat.TYPE_STRUCT)
                .string("m.Node")
                .varint(2)
                .string("kids")
                .varint(1)
                .string("f")
                .varint(2);
        var functions =
                new SaveBytes().varint(2).append(namedFunction("m", "g", 2)).append(namedFunction("m", "h", 2));
        var objects = new SaveBytes().varint(n);
        objects.u8(SaveFormat.OBJECT_LIST).varint(1).u8(0).varint(1).varint(0).varint(1);
        for (var index = 1; index < n; index++) {
            objects.u8(SaveFormat.OBJECT_LIST)
                    .varint(1)
                    .u8(0)
                    .varint(1)
                    .varint(index)
                    .varint((1L << 2) | 1);
        }
        return new SaveFileBuilder()
                .section(
                        SaveFormat.SECTION_SCHEMA,
                        schema(types(node, list(0), function(-1)), functions, new SaveBytes().varint(0)))
                .section(
                        SaveFormat.SECTION_MODULES,
                        new SaveBytes()
                                .u8(1)
                                .backReference(3)
                                .varint(1)
                                .string("v0")
                                .u8(1)
                                .varint(1))
                .section(SaveFormat.SECTION_OBJECTS, objects)
                .section(SaveFormat.SECTION_ROOTS, new SaveBytes().varint(n).u8(0))
                .build();
    }

    @Test
    void aDeepChainOfObjectsHoldingAFunctionRestoresInLinearWork() {
        var target = target(
                "struct Node { kids: List<Node>, f: fn() }\nfn g() {}\nfn h() {}\n" + "var v0: List<Node> = [];");
        assertLinear(n -> restoredCost(target, deepNodes(n), RestoreOracle.FAIL_EVERYTHING, null));
        var missing = target("struct Node { kids: List<Node>, f: fn() }\nfn g() {}\nvar v0: List<Node> = [];");
        assertLinear(
                n -> restoredCost(missing, deepNodes(n), RestoreOracle.FAIL_EVERYTHING, StateMismatchException.class));
    }

    /// A legitimate deep state saves, restores and reloads in work linear in its save, through each kind of
    /// container: lists, arrays, map values, options, struct fields and captures (a map key holds no container,
    /// E0283).
    @Test
    void aDeepStateRestoresAndReloadsInLinearWork() {
        var engine = Engine.builder().build();
        for (var module : DEEP_STATE) {
            var source = List.of(Source.of("m.script", module));
            assertLinear(n -> {
                var vm = engine.newVm(_ -> {});
                vm.loadAll(source);
                vm.call("m", "build", n);
                var save = vm.save();
                var target = engine.newVm(_ -> {});
                var compiled = engine.compileAll(source, target.definitions());
                var restored = costOf(save, () -> target.restore(SavedVm.parse(save), compiled));
                var reloaded = costOf(save, () -> vm.reload(source));
                return new Cost(restored.work() + reloaded.work(), restored.allocated() + reloaded.allocated());
            });
        }
    }

    /// The subscriptions a save holds are listed in their registries at once, not one copy of the registry each.
    @Test
    void manySubscriptionsRestoreInLinearWork() {
        var engine = Engine.builder().declareEvent("hit", ScriptType.I32).build();
        var source = List.of(Source.of("m.script", """
                var subscriptions: List<Subscription> = [];
                var sum = 0;
                export fn build(n: i32) {
                    for i in 0..n { subscriptions.add(events.hit.subscribe(fn(x: i32) { sum += x; })); }
                }
                export fn total() -> i32 { return sum; }
                """));
        assertLinear(SUBSCRIPTIONS, n -> {
            var vm = engine.newVm(_ -> {});
            vm.loadAll(source);
            vm.call("m", "build", n);
            var save = vm.save();
            var target = engine.newVm(_ -> {});
            var compiled = engine.compileAll(source, target.definitions());
            var cost = costOf(save, () -> target.restore(SavedVm.parse(save), compiled));
            target.raise("hit", 2);
            assertThat(target.call("m", "total")).isEqualTo(2 * n);
            return cost;
        });
    }

    // Many mismatches and many entries with nothing behind them.

    /// `n` variables of the module `m`, each of type `i32`.
    private static byte[] variables(int n) {
        var types = new int[n];
        var values = new SaveBytes();
        for (var index = 0; index < n; index++) {
            values.i32(index);
        }
        return save(schema(types(i32())), SaveParts.module(types), new SaveBytes().u8(0), values.u8(0));
    }

    /// The report of many unresolved mismatches is bounded: ten lines in the message, the first thousand
    /// mismatches listed, each description's components cut.
    @Test
    void manyMismatchesAreReportedWithinBounds() {
        var target = target("var other = 1;");
        var count = 1_500;
        var failure = failureOf(target, variables(count));

        assertThat(failure)
                .hasMessageStartingWith(
                        "the save does not match the current code (1500 unresolved):\n  - module 'm': variable 'v0'");
        assertThat(failure).hasMessageEndingWith("\n  ... and 1490 more");
        assertThat(failure).extracting(Throwable::getMessage).asString().hasLineCount(12);
        assertThat(failure)
                .isInstanceOfSatisfying(
                        StateMismatchException.class,
                        exception -> assertThat(exception.unresolved()).hasSize(1_000));
        assertLinear(
                n -> restoredCost(target, variables(n), RestoreOracle.FAIL_EVERYTHING, StateMismatchException.class));
    }

    @Test
    void longNamesInADescriptionAreCut() {
        var name = "v".repeat(1_000);
        var save = save(
                schema(types(i32())),
                new SaveBytes().u8(1).string("m").varint(1).string(name).u8(1).varint(0),
                new SaveBytes().u8(0),
                new SaveBytes().i32(1).u8(0));
        var failure = failureOf(target("var other = 1;"), save);

        assertThat(failure)
                .hasMessage("the save does not match the current code (1 unresolved):\n  - module 'm': variable '"
                        + "v".repeat(200) + "…' of type 'i32' is not in the current code");
        assertThat(failure)
                .isInstanceOfSatisfying(
                        StateMismatchException.class,
                        exception -> assertThat(exception.unresolved().getFirst())
                                .hasFieldOrPropertyWithValue("variable", name));
    }

    /// `n` modules without variables and `n` named functions of other modules, none of which the current code
    /// has.
    private static byte[] emptyEntries(int n) {
        var functions = new SaveBytes().varint(n);
        var modules = new SaveBytes().varint(n);
        for (var index = 0; index < n; index++) {
            functions.append(namedFunction("f" + index, "g", 0));
            modules.string("m" + index).varint(0);
        }
        return save(
                schema(types(function(-1)), functions, new SaveBytes().varint(0)),
                modules,
                new SaveBytes().u8(0),
                new SaveBytes().u8(0));
    }

    @Test
    void manyModulesAndFunctionsWithNothingBehindThemCostLinearWork() {
        var target = RestoreOracle.emptyTarget();
        assertLinear(n ->
                restoredCost(target, emptyEntries(n), RestoreOracle.FAIL_EVERYTHING, StateMismatchException.class));
        assertLinear(n -> restoredCost(target, emptyEntries(n), _ -> Resolution.drop(), null));
    }

    /// A map of `n` entries held by `m.v0`, `Map<m.K, fn()>`, whose key type `enum K { V0(Big), V1(i32) }` has a
    /// struct `Big` of `n` `i32` fields: `n + 1` key columns. One entry selects `V0`, the others `V1`, and each
    /// value is a named function `m.g<i>` the current code lacks, so that each mismatch's path names a key.
    private static byte[] wideKeys(int n) {
        var big = new SaveBytes().u8(SaveFormat.TYPE_STRUCT).string("m.Big").varint(n);
        for (var index = 0; index < n; index++) {
            big.string("f" + index).varint(4);
        }
        var functions = new SaveBytes().varint(n);
        for (var index = 0; index < n; index++) {
            functions.append(namedFunction("m", "g" + index, 3));
        }
        var objects =
                new SaveBytes().u8(1, SaveFormat.OBJECT_MAP, 0, 0).varint(n).u8(0);
        for (var index = 1; index < n; index++) {
            objects.u8(1);
        }
        for (var index = 0; index < n; index++) {
            objects.i32(index);
        }
        for (var index = 1; index < n; index++) {
            objects.i32(index);
        }
        for (var index = 0; index < n; index++) {
            objects.varint(((long) index << 2) | 1);
        }
        return save(
                schema(
                        types(map(1, 3), SaveParts.sum("m.K", 2, 4), big, function(-1), i32()),
                        functions,
                        new SaveBytes().varint(0)),
                SaveParts.module(0),
                objects,
                new SaveBytes().u8(1, 0));
    }

    /// The text of a map key in a path costs what the text shows, not the number of the map's key columns: each
    /// map's columns are indexed by entry once.
    @Test
    void manyMismatchesUnderAMapOfWideKeysCostLinearWork() {
        var target = target("struct Big { f0: i32 }\nenum K { V0(Big), V1(i32) }\nvar v0: Map<K, fn()> = [:];");
        Migration unavailable = mismatch -> switch (mismatch) {
            case Mismatch.FunctionMissing _ -> Resolution.unavailable();
            case Mismatch.FieldMissing _ -> Resolution.drop();
            default -> Resolution.fail();
        };
        assertLinear(n -> restoredCost(target, wideKeys(n), unavailable, null));
        assertLinear(
                n -> restoredCost(target, wideKeys(n), RestoreOracle.FAIL_EVERYTHING, StateMismatchException.class));
    }

    /// How the types of [#sharedTypes(SharedShape, int)] share their components: each level's type refers to the
    /// one below twice, so that `k` levels of a few bytes stand for a tree of `2^k` nodes.
    enum SharedShape {
        /// `T(i) = Result<T(i-1), T(i-1)>`.
        RESULT,
        /// `T(i) = Result<Option<T(i-1)>, Option<T(i-1)>>`.
        OPTION,
        /// `T(i) = struct m.S<i> { f0: T(i-1), f1: T(i-1) }`, named types.
        STRUCT,
        /// The `Result` levels, then `Map<T, T>`: a map's key and value.
        MAP,
        /// `T(i) = fn(T(i-1)) -> T(i-1)`: a function type's parameter and result.
        FUNCTION
    }

    /// A save whose types share their components `k` levels deep, as `shape` says, `T` the top level: the
    /// function `m.f` of type `fn(T)` encloses the lambda `a`, which encloses the lambda `b`, capturing a `T`;
    /// `m.v0`, a `List<fn()>`, holds `a` as a constant and `b` as an unavailable value. A current code without them
    /// compares `f`'s type with its own `f`'s, and describes the unavailable `b`: its capture and its enclosing
    /// functions.
    private static byte[] sharedTypes(SharedShape shape, int k) {
        var levels = new ArrayList<SaveBytes>();
        var top = 2;
        for (var level = 1; level <= k; level++) {
            var below = top;
            switch (shape) {
                case RESULT, MAP -> levels.add(SaveParts.result(below, below));
                case OPTION -> {
                    levels.add(SaveParts.option(below));
                    levels.add(SaveParts.result(below + 1, below + 1));
                }
                case STRUCT -> levels.add(SaveParts.struct("m.S" + level, below, below));
                default -> levels.add(function(below, below));
            }
            top = 2 + levels.size();
        }
        if (shape == SharedShape.MAP) {
            levels.add(map(top, top));
            top = 2 + levels.size();
        }
        var types = new SaveBytes()
                .varint(levels.size() + 4L)
                .append(list(1))
                .append(function(-1))
                .append(i32());
        levels.forEach(types::append);
        types.append(function(-1, top));
        var functions = new SaveBytes()
                .varint(3)
                .append(namedFunction("m", "f", top + 1))
                .append(SaveParts.lambda("m", 0, 1))
                .append(SaveParts.lambda("m", 1, 1, top));
        var objects = new SaveBytes()
                .varint(1)
                .u8(SaveFormat.OBJECT_LIST)
                .varint(0)
                .u8(0)
                .varint(2)
                .varint((1L << SaveFormat.REFERENCE_FLAG_BITS) | SaveFormat.REFERENCE_CONSTANT)
                .varint((2L << SaveFormat.REFERENCE_FLAG_BITS) | SaveFormat.REFERENCE_UNAVAILABLE);
        return save(
                schema(types, functions, new SaveBytes().varint(0)),
                SaveParts.module(0),
                objects,
                new SaveBytes().varint(1).u8(0));
    }

    /// A type that shares its components is never written out as a tree: comparing it with a current type
    /// follows the current type, and the current types of an unavailable value's captures and enclosing
    /// functions are built once per saved type, and only up to the current code's widest type.
    @Test
    void typesThatShareTheirComponentsCostLinearWork() {
        var target = target("var v0: List<fn()> = [];\nfn f(x: i32) { var a = fn() { var b = fn() {}; }; }");
        Migration unavailable =
                mismatch -> mismatch instanceof Mismatch.FunctionMissing ? Resolution.unavailable() : Resolution.drop();
        for (var shape : SharedShape.values()) {
            var base = shape == SharedShape.OPTION ? 3 : 6;
            assertLinear(base, k -> restoredCost(target, sharedTypes(shape, k), unavailable, null));
        }
    }

    @Test
    void theTestedSavesAreValid() {
        for (var save : List.of(
                hostVariablesOfALongTypeName(SMALL),
                listsOfALongVariant(SMALL),
                wideSum(VARIANTS),
                lambdas(SMALL, false),
                deepNodes(SMALL),
                variables(SMALL),
                emptyEntries(SMALL),
                wideKeys(SMALL),
                sharedTypes(SharedShape.RESULT, SMALL / 16),
                sharedTypes(SharedShape.OPTION, SMALL / 32),
                sharedTypes(SharedShape.STRUCT, SMALL / 16),
                sharedTypes(SharedShape.MAP, SMALL / 16),
                sharedTypes(SharedShape.FUNCTION, SMALL / 16))) {
            assertThat(ParseOracle.parse(save)).as("the parse").isNull();
            assertThat(SavedVm.parse(save)).isNotNull();
        }
    }

    /// What a case costs at one size.
    ///
    /// @param work the units of work [WorkMeter] counted
    /// @param allocated the bytes allocated on the case's thread
    private record Cost(long work, long allocated) {}
}
