package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.I64Fixtures.Body;
import be.imgn.script.I64Fixtures.Entity;
import be.imgn.script.I64Fixtures.HandleFunction;
import be.imgn.script.I64Fixtures.HandleRaiser;
import be.imgn.script.I64Fixtures.HandleSnippet;
import be.imgn.script.I64Fixtures.World;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;
import java.util.function.LongUnaryOperator;
import org.junit.jupiter.api.Test;

/// `i64` at the host boundary: a Java `long` is an `i64` wherever the host API meets scripts, passed unboxed where
/// the API is typed, and a `Long` where it boxes.
class I64BoundaryTest {

    /// A handle beyond the range of `i32`.
    private static final long HANDLE = (7L << 32) | 3;

    private final List<String> printed = new ArrayList<>();

    @Test
    void scriptTypeI64IsTheTypeOfAJavaLong() {
        assertThat(ScriptType.I64.name()).isEqualTo("i64");
        assertThat(ScriptType.I64).hasToString("i64").isNotEqualTo(ScriptType.I32);
        assertThatThrownBy(ScriptType.I64::nullable)
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("'i64' cannot be nullable: only Java class types and 'string' can be nullable");
        assertThatThrownBy(() -> ScriptType.of(Long.class)).isExactlyInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ScriptType.of(long.class)).isExactlyInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aConstantOfTheEngineOrOfTheVmIsAnI64() {
        var vm = Engine.builder()
                .defineConstant("limits.handles", ScriptType.I64, Long.MAX_VALUE)
                .build()
                .newVm(printed::add);
        vm.defineConstant("first", ScriptType.I64, HANDLE);

        vm.load(Source.of("game.script", "print(limits.handles);\nprint(first + 1i64);"));

        assertThat(printed).containsExactly(Long.toString(Long.MAX_VALUE), Long.toString(HANDLE + 1));
    }

    @Test
    void aConstantRejectsAValueOfAnotherClass() {
        var vm = Engine.create().newVm(printed::add);

        assertThatThrownBy(() -> vm.defineConstant("first", ScriptType.I64, 3))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("the value of 'first' must be a Long for type 'i64', not an java.lang.Integer");
        assertThatThrownBy(() -> Engine.builder().defineConstant("first", ScriptType.I32, 3L))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("the value of 'first' must be an Integer for type 'i32', not a java.lang.Long");
    }

    @Test
    void aVariableOfTypeI64IsReadAndWrittenUnboxedAndBoxed() {
        var vm = Engine.create().newVm(printed::add);
        var selected = vm.defineVariable("selected", ScriptType.I64, HANDLE);
        var limit = vm.defineReadOnlyVariable("limit", ScriptType.I64, 10L);
        vm.load(Source.of("game.script", "export fn next() { selected += limit; }"));

        vm.call("game", "next");
        assertThat(selected.getLong()).isEqualTo(HANDLE + 10);
        selected.setLong(Long.MIN_VALUE);
        assertThat(selected.get()).isEqualTo(Long.MIN_VALUE);
        selected.set(5L);
        vm.call("game", "next");

        assertThat(selected.getLong()).isEqualTo(15L);
        assertThat(selected.type()).isEqualTo(ScriptType.I64);
        assertThat(limit.isReadOnly()).isTrue();
        assertThat(vm.variable("selected").getLong()).isEqualTo(15L);
    }

    @Test
    void aVariableOfTypeI64RejectsOtherClassesNullAndTheOtherTypedAccessors() {
        var vm = Engine.create().newVm(printed::add);

        assertThatThrownBy(() -> vm.defineVariable("selected", ScriptType.I64, 1))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("the initial value of 'selected' must be a Long for type 'i64', not an java.lang.Integer");
        assertThatThrownBy(() -> vm.defineVariable("selected", ScriptType.I64, null))
                .isExactlyInstanceOf(NullPointerException.class);
        var selected = vm.defineVariable("selected", ScriptType.I64, 1L);
        var count = vm.defineVariable("count", ScriptType.I32, 1);

        assertThatThrownBy(() -> selected.set(1))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("the value of 'selected' must be a Long for type 'i64', not an java.lang.Integer");
        assertThatThrownBy(() -> selected.set(null)).isExactlyInstanceOf(NullPointerException.class);
        assertThatThrownBy(selected::getInt)
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage("'selected' is of type 'i64', not 'i32'");
        assertThatThrownBy(count::getLong)
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage("'count' is of type 'i32', not 'i64'");
        assertThatThrownBy(() -> count.setLong(1L))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage("'count' is of type 'i32', not 'i64'");
        assertThat(selected.getLong()).isEqualTo(1L);
    }

    @Test
    void thePublishedI64VariableOfAModuleIsReadByTheHost() {
        var vm = Engine.create().newVm(printed::add);
        vm.load(Source.of("game.script", "export global var lastHandle = 9000000000i64;"));

        var lastHandle = vm.variable("lastHandle");

        assertThat(lastHandle.type()).isEqualTo(ScriptType.I64);
        assertThat(lastHandle.getLong()).isEqualTo(9_000_000_000L);
        assertThatThrownBy(() -> lastHandle.setLong(1L)).isExactlyInstanceOf(IllegalStateException.class);
    }

    @Test
    void aHostFunctionTakesAndReturnsLongs() throws ReflectiveOperationException {
        var engine = Engine.builder()
                .defineFunction("ecs.next", HandleFunction.class, (handle, offset) -> handle + offset)
                .build();
        var vm = engine.newVm(printed::add);
        vm.defineFunction(
                "ecs.recycled",
                MethodHandles.lookup()
                        .findStatic(World.class, "recycled", MethodType.methodType(long.class, long.class)));
        vm.defineFunction("ecs.negate", LongUnaryOperator.class, value -> -value);

        vm.load(Source.of(
                "game.script",
                "print(ecs.next(30064771075i64, 2));\nprint(ecs.recycled(3i64));\nprint(ecs.negate(i64.max));"));

        assertThat(printed)
                .containsExactly(Long.toString(HANDLE + 2), Long.toString(3L + (1L << 32)), "-" + Long.MAX_VALUE);
    }

    @Test
    void anExportedFunctionIsCalledWithLongsTypedAndBoxed() {
        var vm = Engine.create().newVm(printed::add);
        vm.load(Source.of(
                "ecs.script", "export fn next(handle: i64, offset: i32) -> i64 { return handle + i64(offset); }"));

        var next = vm.function("ecs", "next", HandleFunction.class);

        assertThat(next.apply(HANDLE, 4)).isEqualTo(HANDLE + 4);
        assertThat(vm.call("ecs", "next", HANDLE, 1)).isEqualTo(HANDLE + 1);
        assertThatThrownBy(() -> vm.call("ecs", "next", 1, 1))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must be a Long for type 'i64', not an java.lang.Integer");
        assertThatThrownBy(() -> vm.call("ecs", "next", null, 1)).isExactlyInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> vm.function("ecs", "next", LongUnaryOperator.class))
                .isExactlyInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anExportedFunctionThatOverflowsTraps() {
        var vm = Engine.create().newVm(printed::add);
        vm.load(Source.of(
                "ecs.script", "export fn next(handle: i64, offset: i32) -> i64 { return handle + i64(offset); }"));
        var next = vm.function("ecs", "next", HandleFunction.class);

        assertThatThrownBy(() -> next.apply(Long.MAX_VALUE, 1))
                .isInstanceOfSatisfying(
                        ScriptTrap.class, trap -> assertThat(trap.kind()).isEqualTo(TrapKind.INTEGER_OVERFLOW));
    }

    @Test
    void anEventOfI64ParametersIsRaisedTypedAndBoxed() {
        var vm = Engine.builder()
                .declareEvent("entity.hit", ScriptType.I64, ScriptType.I32)
                .build()
                .newVm(printed::add);
        vm.load(Source.of(
                "game.script", "on entity.hit(handle: i64, amount: i32) { print(\"${handle} ${amount}\"); }"));

        vm.event("entity.hit", HandleRaiser.class).raise(HANDLE, 3);
        vm.raise("entity.hit", -1L, 4);

        assertThat(printed).containsExactly(HANDLE + " 3", "-1 4");
        assertThatThrownBy(() -> vm.raise("entity.hit", 1, 4))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must be a Long for type 'i64', not an java.lang.Integer");
        assertThatThrownBy(() -> Engine.builder().declareEvent("bad", ScriptType.I64.nullable()))
                .isExactlyInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aSnippetOfTypeI64ReturnsALong() {
        var engine = Engine.create();
        var vm = engine.newVm(printed::add);
        vm.defineVariable("selected", ScriptType.I64, HANDLE);

        var compiled = engine.compileSnippet("selected * 2i64", ScriptType.I64, vm.definitions());

        assertThat(compiled.resultType()).contains(ScriptType.I64);
        assertThat(vm.snippet(compiled, LongSupplier.class).getAsLong()).isEqualTo(HANDLE * 2);
        assertThat(vm.snippet("selected + 1i64", HandleSnippet.class).get()).isEqualTo(HANDLE + 1);
        assertThat(vm.evaluate("selected")).isEqualTo(HANDLE);
        assertThat(engine.compileSnippet("selected", vm.definitions()).resultType())
                .isEmpty();
        assertThatThrownBy(() -> engine.compileSnippet("1", ScriptType.I64, vm.definitions()))
                .isInstanceOf(CompilationException.class)
                .hasMessageContaining("E0241: the snippet must produce a value of type 'i64' but produces 'i32'");
        assertThatThrownBy(() -> vm.snippet("selected", IntSupplier.class)).isInstanceOf(CompilationException.class);
    }

    @Test
    void aHostArrayOfI64ElementsBindsALongArray() {
        var vm = Engine.builder()
                .declareHostArray("handles", ScriptType.I64)
                .build()
                .newVm(printed::add);
        var handles = vm.hostArray("handles");
        var values = new long[] {HANDLE, 2, 0};

        handles.bind(2, values);
        vm.load(Source.of(
                "game.script", "for var h in handles { h += 1i64; }\nprint(handles[0]);\nprint(handles.length);"));

        assertThat(handles.columns()).containsExactly(new HostColumn("value", long[].class));
        assertThat(handles.elementType()).isEqualTo(ScriptType.I64);
        assertThat(values).containsExactly(HANDLE + 1, 3, 0);
        assertThat(printed).containsExactly(Long.toString(HANDLE + 1), "2");
        assertThatThrownBy(() -> handles.bind(1, (Object) new int[1]))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("its array must be a long[], not a int[]");
    }

    @Test
    void aHostArrayOfRecordsWithALongComponentHasALongColumn() {
        var vm = Engine.builder()
                .declareStruct(Body.class)
                .declareHostArray("bodies", ScriptType.of(Body.class))
                .build()
                .newVm(printed::add);
        var bodies = vm.hostArray("bodies");
        var owners = new long[] {HANDLE};
        var hps = new int[] {5};
        var speeds = new float[] {1.5f};

        bodies.bind(1, owners, hps, speeds);
        vm.load(Source.of("game.script", "bodies[0].owner += 1i64;\nprint(\"${bodies[0].owner} ${bodies[0].hp}\");"));

        assertThat(bodies.columns())
                .containsExactly(
                        new HostColumn("owner", long[].class),
                        new HostColumn("hp", int[].class),
                        new HostColumn("speed", float[].class));
        assertThat(owners).containsExactly(HANDLE + 1);
        assertThat(printed).containsExactly((HANDLE + 1) + " 5");
    }

    @Test
    void aSavedHostArrayOfI64ElementsIsRestored() {
        var engine = Engine.builder()
                .declareHostArray("handles", ScriptType.I64)
                .saveHostArray("handles")
                .build();
        var vm = engine.newVm(printed::add);
        vm.hostArray("handles").bind(2, (Object) new long[] {HANDLE, Long.MIN_VALUE});
        var save = vm.save();

        var restored = engine.newVm(printed::add);
        var target = new long[3];
        restored.hostArray("handles").bind(0, (Object) target);
        var report = restored.restore(SavedVm.parse(save), List.of());

        assertThat(report).isEmpty();
        assertThat(target).containsExactly(HANDLE, Long.MIN_VALUE, 0);
        assertThat(restored.hostArray("handles").length()).isEqualTo(2);
    }

    @Test
    void aSavedHostArrayOfI32ElementsWidensIntoI64Elements() {
        var old = Engine.builder()
                .declareHostArray("handles", ScriptType.I32)
                .saveHostArray("handles")
                .build()
                .newVm(printed::add);
        old.hostArray("handles").bind(2, (Object) new int[] {-3, Integer.MAX_VALUE});
        var save = old.save();

        var restored = Engine.builder()
                .declareHostArray("handles", ScriptType.I64)
                .saveHostArray("handles")
                .build()
                .newVm(printed::add);
        var target = new long[2];
        restored.hostArray("handles").bind(0, (Object) target);
        var report = restored.restore(SavedVm.parse(save), List.of());

        assertThat(report).isEmpty();
        assertThat(target).containsExactly(-3, Integer.MAX_VALUE);
    }

    @Test
    void aRecordWithALongComponentIsAStructWithAnI64Field() {
        var vm = Engine.builder()
                .declareStruct(Entity.class)
                .defineFunction("ecs.make", HandleFunction.class, (handle, offset) -> handle + offset)
                .build()
                .newVm(printed::add);
        vm.defineVariable("player", ScriptType.of(Entity.class), new Entity(HANDLE, 10));
        vm.load(Source.of("game.script", """
                export fn hurt(entity: Entity, by: i32) -> Entity {
                    return Entity { handle: ecs.make(entity.handle, 1), hp: entity.hp - by };
                }
                print(player.handle);
                """));

        assertThat(vm.call("game", "hurt", new Entity(HANDLE, 10), 3)).isEqualTo(new Entity(HANDLE + 1, 7));
        assertThat(vm.variable("player").get()).isEqualTo(new Entity(HANDLE, 10));
        assertThat(printed).containsExactly(Long.toString(HANDLE));
    }

    @Test
    void aDeclaredClassSeesLongMembersAsI64() {
        var vm = Engine.builder()
                .declareClass(LongUnaryOperator.class)
                .declareClass(World.class, world -> world.mapException("parse", NumberFormatException.class))
                .build()
                .newVm(printed::add);

        vm.load(Source.of("game.script", """
                let world = new World();
                let first = world.spawn();
                world.skip(10i64);
                print(first);
                print(world.spawn() - first);
                print(World.indexOf(World.recycled(first)) == i32.wrap(first));
                print(World.apply(fn(h) => h + 1i64, first));
                print(World.pick(1));
                print(World.pick(1i64));
                print(World.pick(1.5));
                print(World.wide(1));
                print(World.wide(1i64));
                print(World.half(3.0));
                print(match World.parse("12345678901") { Ok(n) => n + 1i64, Err(e) => -1i64 });
                print(match World.parse("x") { Ok(n) => n, Err(e) => -1i64 });
                """));

        assertThat(printed)
                .containsExactly(
                        Long.toString(1L << 40),
                        "11",
                        "true",
                        Long.toString((1L << 40) + 1),
                        "pick(int)",
                        "pick(long)",
                        "pick(double)",
                        "wide(double)",
                        "wide(long)",
                        "1.5",
                        "12345678902",
                        "-1");
    }

    /// A boxed `Long` is a Java class like any other, as a boxed `Integer` is: an opaque value, nullable as its
    /// nullness says, which scripts hold and pass back to Java but never see as an `i64`.
    @Test
    void aBoxedLongIsAnOpaqueValueAsABoxedIntegerIs() {
        var vm = Engine.builder().declareClass(World.class).build().newVm(printed::add);

        vm.load(Source.of(
                "game.script", "let boxed = World.boxed(5i64);\nprint(World.orZero(boxed) + World.orZero(null));"));

        assertThat(printed).containsExactly("5");
        assertThatThrownBy(() -> vm.load(Source.of("long.script", "print(World.boxed(5i64));")))
                .isInstanceOf(CompilationException.class)
                .hasMessageContaining("E0205: cannot print a value of type '<opaque java.lang.Long>?'");
        assertThatThrownBy(() -> vm.load(Source.of("int.script", "print(World.boxedIndex(5i64));")))
                .isInstanceOf(CompilationException.class)
                .hasMessageContaining("E0205: cannot print a value of type '<opaque java.lang.Integer>'");
        assertThatThrownBy(() -> vm.load(Source.of("add.script", "let n = World.boxed(5i64) + 1i64;")))
                .isInstanceOf(CompilationException.class);
    }

    @Test
    void anI32IsNotWidenedToALongParameter() {
        var vm = Engine.builder().declareClass(World.class).build().newVm(printed::add);

        assertThatThrownBy(() -> vm.load(Source.of("game.script", "print(World.recycled(3));")))
                .isInstanceOf(CompilationException.class)
                .hasMessageContaining("expected a value of type 'i64', found 'i32'");
    }

    @Test
    void inspectionWatchesAndTheConsoleShowI64Values() {
        var vm = Engine.builder()
                .defineConstant("limits.handles", ScriptType.I64, Long.MIN_VALUE)
                .declareHostArray("handles", ScriptType.I64)
                .build()
                .newVm(printed::add);
        vm.hostArray("handles").bind(1, (Object) new long[] {HANDLE});
        var selected = vm.defineVariable("selected", ScriptType.I64, HANDLE);
        vm.load(Source.of(
                "game.script", "var last = 9000000000i64;\nexport fn bump() { last += 1i64; selected += 1i64; }"));
        var changes = new ArrayList<String>();
        vm.watch("selected", () -> changes.add("selected"));
        vm.watch("game", "last", () -> changes.add("last"));

        vm.call("game", "bump");
        selected.setLong(selected.getLong());
        var inspection = vm.inspect();

        assertThat(changes).containsExactlyInAnyOrder("selected", "last");
        assertThat(inspection.globals())
                .filteredOn(definition -> definition.name().equals("selected"))
                .singleElement()
                .satisfies(definition -> {
                    assertThat(definition.type()).isEqualTo("i64");
                    assertThat(definition.value()).contains(Long.toString(HANDLE + 1));
                });
        assertThat(inspection.globals())
                .filteredOn(definition -> definition.name().equals("limits.handles"))
                .singleElement()
                .satisfies(definition -> assertThat(definition.value()).contains(Long.toString(Long.MIN_VALUE)));
        assertThat(inspection.modules().getFirst().definitions())
                .filteredOn(definition -> definition.name().equals("last"))
                .singleElement()
                .satisfies(definition -> assertThat(definition.value()).contains("9000000001"));
        assertThat(vm.console("selected * 2i64")).isEqualTo(new ConsoleResult("i64", Long.toString((HANDLE + 1) * 2)));
        assertThat(vm.console("game", "last + handles[0]"))
                .isEqualTo(new ConsoleResult("i64", Long.toString(9_000_000_001L + HANDLE)));
    }

    @Test
    void theGeneratorDrawsI64ValuesForTheHostAsForScripts() {
        var vm = Engine.create().newVm(printed::add);
        var other = Engine.create().newVm(printed::add);
        vm.random().seed(42);
        other.random().seed(42);

        vm.load(Source.of("game.script", """
                print(random.nextI64(9000000000i64));
                print(random.range(-5i64, 5i64));
                print(random.range(i64.min, i64.max));
                """));

        assertThat(printed)
                .containsExactly(
                        Long.toString(other.random().nextI64(9_000_000_000L)),
                        Long.toString(other.random().rangeI64(-5, 5)),
                        Long.toString(other.random().rangeI64(Long.MIN_VALUE, Long.MAX_VALUE)));
        assertThat(vm.random().nextI32(1000)).isEqualTo(other.random().nextI32(1000));
    }

    @Test
    void theHostsI64DrawsCheckTheirArguments() {
        var random = Engine.create().newVm(printed::add).random();

        assertThatThrownBy(() -> random.nextI64(0))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("the bound must be positive: 0");
        assertThatThrownBy(() -> random.rangeI64(2, 1))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("the minimum 2 is greater than the maximum 1");
        for (var draw = 0; draw < 1000; draw++) {
            assertThat(random.nextI64(3)).isBetween(0L, 2L);
            assertThat(random.rangeI64(Long.MAX_VALUE - 1, Long.MAX_VALUE))
                    .isBetween(Long.MAX_VALUE - 1, Long.MAX_VALUE);
        }
        assertThat(random.rangeI64(7, 7)).isEqualTo(7L);
    }
}
