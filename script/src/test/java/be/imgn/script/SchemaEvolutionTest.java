package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.internal.runtime.VmInvariants;
import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntSupplier;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Schema evolution through `vm.restore` and `vm.reload` (milestone 7 design 9.2, 11, 16.3): each row of the
/// table, the state of one version of the code brought to another, with its default outcome (the exact
/// [StateMismatchException], several reported together, the VM left unchanged and usable) and each resolution
/// it accepts, observed in the VM: its values read through the modules' exported functions or the host's
/// handles, its invariants, and a save of it that restores again into the same bytes. Each row a reload can
/// meet runs on both routes ([Route]), with the same outcome: one matcher decides both. A reload cannot meet
/// the rows of host variables, codecs, Java classes, enum constants, host arrays, events and missing or renamed
/// modules: it keeps the VM's engine and host definitions, passes Java objects by identity, and only replaces
/// and adds modules (design 20.2).
@ParameterizedClass
@EnumSource(Metering.class)
class SchemaEvolutionTest {

    /// Where a reload's report says the values of a slot it retired may be held.
    private static final String HELD_BY_JAVA = "<held by Java>";

    private static final String LAYOUT_CHANGED = "was retired by a reload: its layout changed";

    private static final String NOT_IN_THE_CODE = "was retired by a reload: it is not in the current code";

    private static final float FRAME = 1f / 60;

    private final Metering metering;
    private final Engine engine;
    private final List<String> printed = new ArrayList<>();

    SchemaEvolutionTest(Metering metering) {
        this.metering = metering;
        engine = builder().build();
    }

    /// Declares nothing on `vm`: the host of the cases without host definitions.
    private static void noHost(Vm vm) {}

    private Engine.Builder builder() {
        return metering.builder()
                .declareClass(SaveFixtures.Item.class)
                .declareClass(SaveFixtures.Direction.class)
                .declareStruct(SaveFixtures.Stats.class)
                .declareStruct(SaveFixtures.Equipment.class)
                .declareCodec("item", SaveFixtures.Item.class, new SaveFixtures.ItemCodec())
                .defineFunction("item", SaveFixtures.ItemSource.class, SaveFixtures.Item::new)
                .declareEvent("hit", ScriptType.I32);
    }

    private static List<Source> sources(String... modules) {
        var sources = new ArrayList<Source>();
        for (var module : modules) {
            var colon = module.indexOf(':');
            sources.add(Source.of(module.substring(0, colon).strip() + ".script", module.substring(colon + 1)));
        }
        return sources;
    }

    /// Returns the save of a VM of `engine` that `host` prepared, with `modules`, `name: text` each, loaded.
    private static byte[] save(Engine engine, Consumer<Vm> host, String... modules) {
        var vm = engine.newVm(_ -> {});
        host.accept(vm);
        vm.loadAll(sources(modules));
        return vm.save();
    }

    private byte[] save(String... modules) {
        return save(engine, SchemaEvolutionTest::noHost, modules);
    }

    /// Returns the old version of a row's code, `modules`, whose state meets the current code by `route`.
    private static Old save(Route route, String... modules) {
        return new Old(route, List.of(modules));
    }

    /// Restores `bytes` into a new VM of `engine` that `host` prepared, with `modules`, under `migration`;
    /// checks the VM's invariants, and that its save restores again into a VM that saves the same bytes.
    private Restored restore(Engine engine, Consumer<Vm> host, byte[] bytes, Migration migration, String... modules) {
        var vm = engine.newVm(printed::add);
        host.accept(vm);
        var compiled = engine.compileAll(sources(modules), vm.definitions());
        var report = vm.restore(SavedVm.parse(bytes), compiled, migration);
        VmInvariants.check(vm);
        checkRestoresAgain(engine, host, vm, compiled);
        return new Restored(vm, report, List.of());
    }

    private Restored restore(byte[] bytes, Migration migration, String... modules) {
        return restore(engine, SchemaEvolutionTest::noHost, bytes, migration, modules);
    }

    /// Brings the state of `old` to the current code, `modules`, under `migration`, by `old`'s route, and
    /// checks the VM as [#restore(Engine, Consumer, byte[], Migration, String...)] or [#reload(Old, Migration,
    /// String...)] does.
    private Restored restore(Old old, Migration migration, String... modules) {
        return switch (old.route()) {
            case RESTORE -> restore(save(old.sources()), migration, modules);
            case RELOAD -> reload(old, migration, modules);
        };
    }

    /// Loads the modules of `old` into a new VM of [#engine], whose prints are recorded from then on, and
    /// reloads `modules` into it under `migration`; checks the VM's invariants after a reload, and that its
    /// save restores again into a VM that saves the same bytes. The report's entries of the slots the reload
    /// retired, which it appends to the matcher's (plan refinement 2), are returned apart.
    private Restored reload(Old old, Migration migration, String... modules) {
        var loaded = new AtomicBoolean();
        var vm = engine.newVm(text -> {
            if (loaded.get()) {
                printed.add(text);
            }
        });
        vm.loadAll(sources(old.sources()));
        loaded.set(true);
        var slots = VmInvariants.slotsOf(vm);

        var report = vm.reload(sources(modules), migration);

        VmInvariants.checkAfterReload(vm, slots);
        checkRestoresAgain(engine, SchemaEvolutionTest::noHost, vm, modules);
        var matched = new ArrayList<Mismatch>();
        var retired = new ArrayList<Mismatch>();
        for (var mismatch : report) {
            if (mismatch instanceof Mismatch.FunctionMissing missing
                    && missing.path().equals(HELD_BY_JAVA)) {
                assertThat(missing.reason()).startsWith("was retired by a reload: ");
                retired.add(missing);
            } else {
                assertThat(retired)
                        .as("the retired slots, after the matcher's mismatches")
                        .isEmpty();
                matched.add(mismatch);
            }
        }
        return new Restored(vm, matched, retired);
    }

    /// Checks that the save of `vm`, a VM of `engine` that `host` prepared, running `modules`, restores with
    /// the same code under a migration that fails every mismatch into a VM that saves the same bytes.
    private static void checkRestoresAgain(Engine engine, Consumer<Vm> host, Vm vm, String... modules) {
        var again = engine.newVm(_ -> {});
        host.accept(again);
        checkRestoresAgain(vm, again, engine.compileAll(sources(modules), again.definitions()));
    }

    /// Checks as [#checkRestoresAgain(Engine, Consumer, Vm, String...)] does, with the modules `compiled` for
    /// `vm`'s restore: compiled once, they serve both VMs, whose host prepared the same definitions.
    private static void checkRestoresAgain(Engine engine, Consumer<Vm> host, Vm vm, List<CompiledModule> compiled) {
        var again = engine.newVm(_ -> {});
        host.accept(again);
        checkRestoresAgain(vm, again, compiled);
    }

    private static void checkRestoresAgain(Vm vm, Vm again, List<CompiledModule> compiled) {
        var saved = vm.save();
        assertThat(again.restore(SavedVm.parse(saved), compiled, _ -> Resolution.fail()))
                .isEmpty();
        VmInvariants.check(again);
        assertThat(again.save()).as("the save of the VM restored again").isEqualTo(saved);
    }

    /// Restores as [#restore(Engine, Consumer, byte[], Migration, String...)] does, and checks that it fails
    /// with the unresolved mismatches `lines`, in order, the VM unchanged and usable.
    private void assertUnresolved(
            Engine engine, Consumer<Vm> host, byte[] bytes, Migration migration, String[] modules, String... lines) {
        var vm = engine.newVm(printed::add);
        host.accept(vm);
        var compiled = engine.compileAll(sources(modules), vm.definitions());
        assertThatThrownBy(() -> vm.restore(SavedVm.parse(bytes), compiled, migration))
                .isInstanceOf(StateMismatchException.class)
                .hasMessage(unresolvedMessage(lines));
        VmInvariants.check(vm);
        assertThat(vm.evaluate("1 + 1")).isEqualTo(2);
    }

    /// Brings the state of `old` to `modules` under `migration` as [#restore(Old, Migration, String...)] does,
    /// and checks that it fails with the unresolved mismatches `lines`, in order, the VM unchanged and usable:
    /// a reload matches the state before it changes anything (design 11.5 phase 1).
    private void assertUnresolved(Old old, Migration migration, String[] modules, String... lines) {
        if (old.route() == Route.RESTORE) {
            assertUnresolved(engine, SchemaEvolutionTest::noHost, save(old.sources()), migration, modules, lines);
            return;
        }
        var vm = engine.newVm(_ -> {});
        vm.loadAll(sources(old.sources()));
        var before = vm.save();
        var slots = VmInvariants.slotsOf(vm);

        assertThatThrownBy(() -> vm.reload(sources(modules), migration))
                .isInstanceOf(StateMismatchException.class)
                .hasMessage(unresolvedMessage(lines));

        VmInvariants.checkAfterReload(vm, slots);
        assertThat(vm.save()).as("the save of the VM after the failed reload").isEqualTo(before);
        assertThat(vm.evaluate("1 + 1")).isEqualTo(2);
    }

    private void assertUnresolved(Old old, Migration migration, String module, String... lines) {
        assertUnresolved(old, migration, new String[] {module}, lines);
    }

    private static String unresolvedMessage(String... lines) {
        var expected = new StringBuilder("the save does not match the current code (")
                .append(lines.length)
                .append(" unresolved):");
        for (var line : lines) {
            expected.append("\n  - ").append(line);
        }
        return expected.toString();
    }

    private static String[] modules(String... modules) {
        return modules;
    }

    // Module variables.

    @ParameterizedTest
    @EnumSource
    void aMissingVariableFailsByDefaultAndMayBeDroppedOrRenamedWithoutItsInitialiser(Route route) {
        var old = save(route, "m: var hp = 5;\nvar keep = 1;");
        var current = """
                m:
                fn noted(value: i32) -> i32 { print("initialised"); return value; }
                var health = noted(0);
                var keep = 2;
                export fn show() -> string { return "${health} ${keep}"; }
                """;
        assertUnresolved(
                old, Migration.DEFAULT, current, "module 'm': variable 'hp' of type 'i32' is not in the current code");

        var dropped = restore(old, _ -> Resolution.drop(), current);
        assertThat(printed).containsExactly("initialised");
        printed.clear();
        var renamed = restore(old, _ -> Resolution.rename("health"), current);

        assertThat(dropped.call("m", "show")).isEqualTo("0 1");
        assertThat(dropped.report()).containsExactly(new Mismatch.VariableMissing("m", "hp", "i32"));
        assertThat(renamed.call("m", "show")).isEqualTo("5 1");
        assertThat(printed).isEmpty();
    }

    @ParameterizedTest
    @EnumSource
    void aVariableWhoseTypeChangedFailsByDefaultAndMayBeResetOrConverted(Route route) {
        var old = save(route, "m: var hp = 5;\nlet kept = 3;");
        var current = """
                m:
                fn noted() -> f32 { print("initialised"); return 0.5; }
                var hp = noted();
                var kept = 0;
                export fn show() -> string { return "${hp} ${kept}"; }
                """;
        assertUnresolved(
                old,
                Migration.DEFAULT,
                current,
                "module 'm': variable 'hp' was of type 'i32' and is now of type 'f32'");

        var reset = restore(old, _ -> Resolution.reset(), current);
        assertThat(printed).containsExactly("initialised");
        printed.clear();
        var converted = restore(old, _ -> Resolution.convert(value -> (Integer) value * 1.5f), current);

        assertThat(reset.call("m", "show")).isEqualTo("0.5 3");
        assertThat(converted.call("m", "show")).isEqualTo("7.5 3");
        assertThat(printed).isEmpty();
    }

    /// An `i32` widens to an `i64` without a question, in a variable and in a struct field. A converter receives an
    /// `i64` as a `Long` and gives one as a `Long`; a replacement of an `i64` is a `Long`, and a value of another
    /// class is rejected.
    @ParameterizedTest
    @EnumSource
    void anI64IsConvertedToAndFromALong(Route route) {
        var old = save(route, "m: struct P { x: i32 }\nvar hp = 5;\nvar big = 9000000000i64;\nvar p = P { x: 2 };");
        var current = """
                m:
                struct P { x: i64 }
                var hp = 0i64;
                var big = 0;
                var p = P { x: 0i64 };
                export fn show() -> string { return "${hp} ${big} ${p.x}"; }
                """;
        assertUnresolved(
                old,
                Migration.DEFAULT,
                current,
                "module 'm': variable 'big' was of type 'i64' and is now of type 'i32'");

        var converted = restore(old, _ -> Resolution.convert(value -> (int) ((Long) value / 1_000_000_000L)), current);
        var floats = save(route, "m: var hp = 0.5;");
        var replaced = restore(
                floats,
                mismatch -> mismatch instanceof Mismatch.VariableTypeChanged
                        ? Resolution.convert(_ -> {
                            throw new IllegalStateException("boom");
                        })
                        : Resolution.replace(-1L),
                "m: var hp = 0i64;\nexport fn get() -> i64 { return hp; }");

        assertThat(converted.call("m", "show")).isEqualTo("5 9 2");
        assertThat(replaced.call("m", "get")).isEqualTo(-1L);
        assertUnresolved(
                floats,
                _ -> Resolution.convert(value -> value),
                "m: var hp = 0i64;",
                "the value at 'm.hp' was rejected: the converter returned a value that is not an i64"
                        + " (not accepted: convert(…) is no answer to it)");
    }

    /// R2-m9: a converter's exception is a value rejected at its path, which `replace` may answer.
    @ParameterizedTest
    @EnumSource
    void aConverterThatThrowsIsAValueRejectedThatMayBeReplaced(Route route) {
        var old = save(route, "m: var hp = 5;");
        var current = "m: var hp = 0.5;\nexport fn get() -> f32 { return hp; }";
        Function<Mismatch, Resolution> converting = mismatch -> Resolution.convert(_ -> {
            throw new IllegalStateException("boom");
        });
        assertUnresolved(
                old,
                mismatch -> mismatch instanceof Mismatch.VariableTypeChanged
                        ? converting.apply(mismatch)
                        : Resolution.fail(),
                current,
                "the value at 'm.hp' was rejected: the converter threw java.lang.IllegalStateException: boom");

        var replaced = restore(
                old,
                mismatch -> mismatch instanceof Mismatch.VariableTypeChanged
                        ? converting.apply(mismatch)
                        : Resolution.replace(2.5f),
                current);

        assertThat(replaced.call("m", "get")).isEqualTo(2.5f);
    }

    /// A reset variable's saved value is not restored, so what it alone held is never matched: here a function
    /// the code no longer has.
    @ParameterizedTest
    @EnumSource
    void aResetVariableDoesNotAskAboutWhatItsSavedValueHeld(Route route) {
        var old = save(route, "m: fn twice(x: i32) -> i32 { return x * 2; }\nvar f = [twice];");
        var current = "m: var f = 1;\nexport fn get() -> i32 { return f; }";
        var asked = new Recorder(_ -> Resolution.reset());

        var reset = restore(old, asked, current);

        assertThat(reset.call("m", "get")).isEqualTo(1);
        assertThat(asked.asked)
                .containsExactly(new Mismatch.VariableTypeChanged("m", "f", "List<fn(i32) -> i32>", "i32"));
        assertThat(reset.retired()).isEqualTo(retired(route, "m.twice", "fn(i32) -> i32", NOT_IN_THE_CODE));
    }

    // Host variables whose values are saved.

    @Test
    void aSavedHostVariableTakesItsValueAndANewOneKeepsTheHosts() {
        var bytes = save(engine, vm -> vm.defineVariable("player.gold", ScriptType.I32, 12), "m: var x = 1;");

        var restored = restore(
                engine,
                vm -> {
                    vm.defineVariable("player.gold", ScriptType.I32, 0);
                    vm.defineVariable("player.silver", ScriptType.I32, 3);
                },
                bytes,
                Migration.DEFAULT,
                "m: var x = 1;");

        assertThat(restored.vm().evaluate("player.gold + player.silver")).isEqualTo(15);
    }

    @Test
    void aMissingSavedHostVariableFailsByDefaultAndMayBeDroppedOrRenamed() {
        var bytes = save(engine, vm -> vm.defineVariable("player.gold", ScriptType.I32, 12), "m: var x = 1;");
        assertUnresolved(
                engine,
                SchemaEvolutionTest::noHost,
                bytes,
                Migration.DEFAULT,
                modules("m: var x = 1;"),
                "host variable 'player.gold' of type 'i32' is not defined");

        var dropped = restore(engine, SchemaEvolutionTest::noHost, bytes, _ -> Resolution.drop(), "m: var x = 1;");
        var renamed = restore(
                engine,
                vm -> vm.defineVariable("player.coins", ScriptType.I32, 0),
                bytes,
                _ -> Resolution.rename("player.coins"),
                "m: var x = 1;");

        assertThat(dropped.report()).hasSize(1);
        assertThat(renamed.vm().evaluate("player.coins")).isEqualTo(12);
    }

    /// R2-S9: a saved host variable whose current one is read-only, a constant or of a Java type is missing;
    /// `drop` keeps the host's value.
    @Test
    void aSavedHostVariableNowReadOnlyAConstantOrOfAJavaTypeIsMissing() {
        var bytes = save(engine, vm -> vm.defineVariable("player.gold", ScriptType.I32, 12), "m: var x = 1;");
        Consumer<Vm> readOnly = vm -> vm.defineReadOnlyVariable("player.gold", ScriptType.I32, 1);
        Consumer<Vm> constant = vm -> vm.defineConstant("player.gold", ScriptType.I32, 2);
        Consumer<Vm> javaTyped = vm ->
                vm.defineVariable("player.gold", ScriptType.of(SaveFixtures.Item.class), new SaveFixtures.Item(3));

        assertUnresolved(
                engine,
                readOnly,
                bytes,
                Migration.DEFAULT,
                modules("m: var x = 1;"),
                "host variable 'player.gold' of type 'i32' is now read-only");
        assertUnresolved(
                engine,
                constant,
                bytes,
                Migration.DEFAULT,
                modules("m: var x = 1;"),
                "host variable 'player.gold' of type 'i32' is now a constant");
        assertUnresolved(
                engine,
                javaTyped,
                bytes,
                Migration.DEFAULT,
                modules("m: var x = 1;"),
                "host variable 'player.gold' of type 'i32' is now of a Java type");
        var keptReadOnly = restore(engine, readOnly, bytes, _ -> Resolution.drop(), "m: var x = 1;");
        var keptConstant = restore(engine, constant, bytes, _ -> Resolution.drop(), "m: var x = 1;");
        var keptItem = restore(engine, javaTyped, bytes, _ -> Resolution.drop(), "m: var x = 1;");

        assertThat(keptReadOnly.vm().evaluate("player.gold")).isEqualTo(1);
        assertThat(keptConstant.vm().evaluate("player.gold")).isEqualTo(2);
        assertThat(keptItem.vm().evaluate("player.gold.id()")).isEqualTo(3);
    }

    @Test
    void aSavedHostVariableWhoseTypeChangedFailsByDefaultAndMayKeepTheHostsValueOrConvert() {
        var bytes = save(
                engine,
                vm -> vm.defineVariable(
                        "player.stats", ScriptType.of(SaveFixtures.Stats.class), new SaveFixtures.Stats(4, 1.5f)),
                "m: var x = 1;");
        Consumer<Vm> asFloat = vm -> vm.defineVariable("player.stats", ScriptType.F32, 0.25f);
        assertUnresolved(
                engine,
                asFloat,
                bytes,
                Migration.DEFAULT,
                modules("m: var x = 1;"),
                "host variable 'player.stats' was of type 'Stats' and is now of type 'f32'");

        var reset = restore(engine, asFloat, bytes, _ -> Resolution.reset(), "m: var x = 1;");
        var kept = restore(
                engine,
                vm -> vm.defineVariable(
                        "player.stats", ScriptType.of(SaveFixtures.Stats.class), new SaveFixtures.Stats(0, 0f)),
                bytes,
                Migration.DEFAULT,
                "m: var x = 1;");

        assertThat(reset.vm().evaluate("player.stats")).isEqualTo(0.25f);
        assertThat(kept.vm().variable("player.stats").get()).isEqualTo(new SaveFixtures.Stats(4, 1.5f));
        var gold = save(engine, vm -> vm.defineVariable("player.gold", ScriptType.I32, 12), "m: var x = 1;");
        var converted = restore(
                engine,
                vm -> vm.defineVariable("player.gold", ScriptType.F32, 0f),
                gold,
                _ -> Resolution.convert(value -> (Integer) value / 2.0f),
                "m: var x = 1;");
        assertThat(converted.vm().evaluate("player.gold")).isEqualTo(6.0f);
    }

    // Host variables the host binds: of Java types, or structs with Java-typed fields; their values are not saved.

    @Test
    void aBindingHostVariableKeepsTheHostsValueAndIsCheckedByNameAndType() {
        var item = ScriptType.of(SaveFixtures.Item.class);
        var kit = ScriptType.of(SaveFixtures.Equipment.class);
        Consumer<Vm> saving = vm -> {
            vm.defineVariable("player.item", item, new SaveFixtures.Item(1));
            vm.defineVariable("player.kit", kit, new SaveFixtures.Equipment(new SaveFixtures.Item(2), 3));
        };
        var bytes = save(engine, saving, "m: var x = 1;");
        Consumer<Vm> asI32 = vm -> {
            vm.defineVariable("player.item", ScriptType.I32, 7);
            vm.defineVariable("player.kit", ScriptType.of(SaveFixtures.Stats.class), new SaveFixtures.Stats(1, 1f));
        };
        assertUnresolved(
                engine,
                SchemaEvolutionTest::noHost,
                bytes,
                Migration.DEFAULT,
                modules("m: var x = 1;"),
                "host variable 'player.item' of type 'Item' is not defined",
                "host variable 'player.kit' of type 'Equipment' is not defined");
        assertUnresolved(
                engine,
                asI32,
                bytes,
                _ -> Resolution.convert(value -> value),
                modules("m: var x = 1;"),
                "host variable 'player.item' was of type 'Item' and is now of type 'i32' (not accepted: convert(…) is"
                        + " no answer to it)",
                "host variable 'player.kit' was of type 'Equipment' and is now of type 'Stats' (not accepted:"
                        + " convert(…) is no answer to it)");

        var kept = restore(
                engine,
                vm -> {
                    vm.defineVariable("player.item", item, new SaveFixtures.Item(5));
                    vm.defineVariable("player.kit", kit, new SaveFixtures.Equipment(new SaveFixtures.Item(6), 7));
                },
                bytes,
                Migration.DEFAULT,
                "m: var x = 1;");
        var reset = restore(engine, asI32, bytes, _ -> Resolution.reset(), "m: var x = 1;");
        var dropped = restore(engine, SchemaEvolutionTest::noHost, bytes, _ -> Resolution.drop(), "m: var x = 1;");
        var renamed = restore(
                engine,
                vm -> {
                    vm.defineVariable("hero.item", item, new SaveFixtures.Item(8));
                    vm.defineVariable("hero.kit", kit, new SaveFixtures.Equipment(new SaveFixtures.Item(9), 1));
                },
                bytes,
                mismatch -> Resolution.rename(
                        ((Mismatch.HostVariableMissing) mismatch).path().replace("player", "hero")),
                "m: var x = 1;");

        assertThat(kept.vm().evaluate("player.item.id() + player.kit.item.id() + player.kit.count"))
                .isEqualTo(18);
        assertThat(reset.vm().evaluate("player.item")).isEqualTo(7);
        assertThat(reset.report()).hasSize(2);
        assertThat(dropped.report()).hasSize(2);
        assertThat(renamed.vm().evaluate("hero.item.id()")).isEqualTo(8);
    }

    // Fields of structs and variants.

    @ParameterizedTest
    @EnumSource
    void anAddedFieldTakesItsDefaultOrItsZeroValue(Route route) {
        var old = save(route, "m: struct P { x: i32 }\nvar p = P { x: 2 };");

        var restored = restore(old, Migration.DEFAULT, """
                m:
                struct Q { a: i32, s: string? }
                struct P { x: i32, d: i32 = 7, n: i32, s: string, t: string?, l: List<i32>, q: Q, f: f32, b: bool }
                var p = P { x: 0, n: 1, s: "s", t: "t", l: [1], q: Q { a: 1, s: "a" }, f: 1.0, b: true };
                export fn show() -> string {
                    return "${p.x} ${p.d} ${p.n} [${p.s}] ${p.t == null} ${p.l.length} ${p.q.a} ${p.q.s == null}"
                        + " ${p.f} ${p.b}";
                }
                """);

        assertThat(restored.call("m", "show")).isEqualTo("2 7 0 [] true 0 0 true 0.0 false");
        assertThat(restored.report()).isEmpty();
    }

    /// X4, R2-m7: an added field of a type without a zero value asks the host, who may replace it with a scalar
    /// host value only; one of a sum type needs a default in code.
    @ParameterizedTest
    @EnumSource
    void anAddedFieldWithoutDefaultOrZeroValueFailsByDefaultAndMayBeReplacedByAScalar(Route route) {
        var old = save(route, "m: struct P { x: i32 }\nvar p = P { x: 2 };");
        var withEnum = "m: enum S { A, B }\nstruct P { x: i32, s: S }\nvar p = P { x: 0, s: S.A };";
        assertUnresolved(old, Migration.DEFAULT, withEnum, "'m.P' has a new field 's' of type 'm.S' without a default");
        assertUnresolved(
                old,
                _ -> Resolution.replace(1),
                withEnum,
                "'m.P' has a new field 's' of type 'm.S' without a default (not accepted: replace(1) is not possible:"
                        + " the field takes a scalar host value of its type)");

        var replaced = restore(
                old,
                _ -> Resolution.replace(new SaveFixtures.Item(4)),
                "m: struct P { x: i32, it: Item }\nvar p = P { x: 0, it: item(1) };\n"
                        + "export fn show() -> i32 { return p.x * 10 + p.it.id(); }");
        var defaulted = restore(
                old,
                Migration.DEFAULT,
                "m: enum S { A, B }\nstruct P { x: i32, s: S = S.B }\nvar p = P { x: 0 };\n"
                        + "export fn show() -> i32 { return match p.s { S.A => 1, S.B => 2 }; }");

        assertThat(replaced.call("m", "show")).isEqualTo(24);
        assertThat(defaulted.call("m", "show")).isEqualTo(2);
    }

    @ParameterizedTest
    @EnumSource
    void aMissingFieldFailsByDefaultAndMayBeDroppedOrRenamed(Route route) {
        var old =
                save(route, "m: struct P { x: i32, y: i32 }\nvar p = P { x: 2, y: 3 };\nvar ps = [P { x: 4, y: 5 }];");
        var current = """
                m:
                struct P { x: i32, z: i32 }
                var p = P { x: 0, z: 0 };
                var ps: List<P> = [];
                export fn show() -> string { return "${p.x} ${p.z} ${ps[0].x} ${ps[0].z}"; }
                """;
        assertUnresolved(old, Migration.DEFAULT, current, "'m.P' has no field 'y' in the current code");

        var dropped = restore(old, _ -> Resolution.drop(), current);
        var renamed = restore(old, _ -> Resolution.rename("z"), current);

        assertThat(dropped.call("m", "show")).isEqualTo("2 0 4 0");
        assertThat(renamed.call("m", "show")).isEqualTo("2 3 4 5");
        assertThat(renamed.report()).containsExactly(new Mismatch.FieldMissing("m.P", "y"));
    }

    @ParameterizedTest
    @EnumSource
    void aFieldWhoseTypeChangedFailsByDefaultAndMayBeResetOrConverted(Route route) {
        var old = save(route, "m: struct P { x: i32, y: i32 = 1 }\nvar p = P { x: 2, y: 3 };");
        var current = """
                m:
                struct P { x: f32, y: string = "one" }
                var p = P { x: 0.0 };
                export fn show() -> string { return "${p.x} ${p.y}"; }
                """;
        assertUnresolved(
                old,
                Migration.DEFAULT,
                current,
                "field 'm.P.x' was of type 'i32' and is now of type 'f32'",
                "field 'm.P.y' was of type 'i32' and is now of type 'string'");

        var restored = restore(
                old,
                mismatch -> ((Mismatch.FieldTypeChanged) mismatch).field().equals("x")
                        ? Resolution.convert(value -> (Integer) value + 0.5f)
                        : Resolution.reset(),
                current);
        var zero = restore(
                old,
                _ -> Resolution.reset(),
                "m: struct P { x: f32, y: string }\nvar p = P { x: 1.0, y: \"a\" };\n"
                        + "export fn show() -> string { return \"${p.x} [${p.y}]\"; }");

        assertThat(restored.call("m", "show")).isEqualTo("2.5 one");
        assertThat(zero.call("m", "show")).isEqualTo("0.0 []");
    }

    /// A converted value that is rejected and stays unresolved fails the restore or the reload with a
    /// [StateMismatchException] naming it, wherever the field is: an `i32`, `f32` or `bool` column of a list, an
    /// array, a map's key or value, a struct inside an element, an `Option`'s payload; a converter that returns a
    /// value of another class and one that throws alike. A reload is then rolled back.
    @ParameterizedTest
    @EnumSource
    void aRejectedConvertedValueInsideACollectionFailsNamingIt(Route route) {
        var holders = List.of(
                new String[] {"var s = [S { b: \"x\" }];", "var s: List<S> = [];"},
                new String[] {"var s: Array<S> = [S { b: \"x\" }];", "var s: Array<S> = [];"},
                new String[] {"var s = [S { b: \"x\" }: 1];", "var s: Map<S, i32> = [:];"},
                new String[] {"var s = [1: S { b: \"x\" }];", "var s: Map<i32, S> = [:];"},
                new String[] {
                    "struct T { s: S }\nvar s = [T { s: S { b: \"x\" } }];", "struct T { s: S }\nvar s: List<T> = [];"
                },
                new String[] {"var s: List<Option<S>> = [Some(S { b: \"x\" })];", "var s: List<Option<S>> = [];"});
        List<Function<@Nullable Object, @Nullable Object>> converters = List.of(_ -> "neither", _ -> {
            throw new IllegalStateException("boom");
        });
        for (var holder : holders) {
            var old = save(route, "m: struct S { b: string }\n" + holder[0]);
            for (var fieldType : List.of("i32", "f32", "bool")) {
                for (var converter : converters) {
                    assertRejected(
                            old,
                            mismatch -> mismatch instanceof Mismatch.FieldTypeChanged
                                    ? Resolution.convert(converter)
                                    : Resolution.fail(),
                            "m: struct S { b: " + fieldType + " }\n" + holder[1],
                            "the value at 'm.s");
                }
            }
        }
    }

    /// Brings the state of `old` to `module` under `migration`, and checks that it fails with a
    /// [StateMismatchException] whose only mismatch is a [Mismatch.ValueRejected] at a path starting with
    /// `pathStart`; the VM unchanged and usable.
    private void assertRejected(Old old, Migration migration, String module, String pathStart) {
        var vm = engine.newVm(_ -> {});
        byte[] before;
        if (old.route() == Route.RESTORE) {
            before = save(old.sources());
            var compiled = engine.compileAll(sources(module), vm.definitions());
            assertThatThrownBy(() -> vm.restore(SavedVm.parse(before), compiled, migration))
                    .as(module)
                    .isInstanceOfSatisfying(
                            StateMismatchException.class,
                            failure -> assertThat(failure.unresolved())
                                    .singleElement()
                                    .isInstanceOf(Mismatch.ValueRejected.class))
                    .hasMessageContaining(pathStart);
            VmInvariants.check(vm);
        } else {
            vm.loadAll(sources(old.sources()));
            before = vm.save();
            var slots = VmInvariants.slotsOf(vm);
            assertThatThrownBy(() -> vm.reload(sources(module), migration))
                    .as(module)
                    .isInstanceOfSatisfying(
                            StateMismatchException.class,
                            failure -> assertThat(failure.unresolved())
                                    .singleElement()
                                    .isInstanceOf(Mismatch.ValueRejected.class))
                    .hasMessageContaining(pathStart);
            VmInvariants.checkAfterReload(vm, slots);
            assertThat(vm.save())
                    .as("the save of the VM after the failed reload")
                    .isEqualTo(before);
        }
        assertThat(vm.evaluate("1 + 1")).isEqualTo(2);
    }

    /// M1 (plan amendment 138): what a migration throws, from `resolve` or as an `Error` from a converter,
    /// propagates as it is, before any change: a restore's VM stays usable and can restore again, a reload's VM
    /// is unchanged. An exception a converter throws instead rejects the value
    /// ([#aRejectedConvertedValueInsideACollectionFailsNamingIt(Route)]).
    @ParameterizedTest
    @EnumSource
    void whatAMigrationThrowsPropagatesAndLeavesTheVmUnchanged(Route route) {
        var old = List.of("m: struct S { b: string }\nvar s = [S { b: \"1\" }];\nexport fn n() -> i32 { return 7; }");
        var current = "m: struct S { b: i32 }\nvar s = [S { b: 2 }];\nexport fn n() -> i32 { return s[0].b; }";
        var thrown = new IllegalStateException("the migration fails");
        var error = new AssertionError("the converter fails");
        List<Migration> migrations = List.of(
                _ -> {
                    throw thrown;
                },
                _ -> Resolution.convert(_ -> {
                    throw error;
                }));
        var vm = engine.newVm(_ -> {});
        if (route == Route.RELOAD) {
            vm.loadAll(sources(old.toArray(String[]::new)));
        }
        var before = route == Route.RELOAD ? vm.save() : save(old.toArray(String[]::new));
        var slots = VmInvariants.slotsOf(vm);
        for (var migration : migrations) {
            ThrowingCallable bringOver = route == Route.RELOAD
                    ? () -> vm.reload(sources(current), migration)
                    : () -> vm.restore(
                            SavedVm.parse(before), engine.compileAll(sources(current), vm.definitions()), migration);

            assertThatThrownBy(bringOver).isIn(thrown, error);
            if (route == Route.RELOAD) {
                VmInvariants.checkAfterReload(vm, slots);
                assertThat(vm.save()).isEqualTo(before);
                assertThat(vm.call("m", "n")).isEqualTo(7);
            }
        }
        if (route == Route.RESTORE) {
            vm.restore(
                    SavedVm.parse(before),
                    engine.compileAll(sources(current), vm.definitions()),
                    _ -> Resolution.convert(value -> Integer.parseInt((String) value)));
            assertThat(vm.call("m", "n")).isEqualTo(1);
        }
    }

    /// R2-m7: a changed field of a sum type has no zero value to reset to.
    @ParameterizedTest
    @EnumSource
    void aChangedFieldOfASumTypeCannotBeReset(Route route) {
        var old = save(route, "m: struct P { k: i32 }\nvar p = P { k: 2 };");

        assertUnresolved(
                old,
                _ -> Resolution.reset(),
                "m: enum S { A }\nstruct P { k: S }\nvar p = P { k: S.A };",
                "field 'm.P.k' was of type 'i32' and is now of type 'm.S' (not accepted: reset() is not possible: the"
                        + " field has no default and its type no zero value)");
    }

    @ParameterizedTest
    @EnumSource
    void aVariantsFieldsMatchByNameAndAMissingOneIsAFieldOfTheVariant(Route route) {
        var old = save(route, "m: enum S { A, B { w: i32, h: i32 } }\nvar s = S.B { w: 2, h: 3 };");
        var current = """
                m:
                enum S { B { h: i32, d: i32 }, A }
                var s = S.A;
                export fn show() -> string { return match s { S.B { h, d } => "${h} ${d}", S.A => "a" }; }
                """;
        assertUnresolved(old, Migration.DEFAULT, current, "'m.S.B' has no field 'w' in the current code");

        var restored = restore(old, _ -> Resolution.drop(), current);

        assertThat(restored.call("m", "show")).isEqualTo("3 0");
    }

    /// X7: a conversion that makes two keys of a map equal fails, or drops the later entry.
    @ParameterizedTest
    @EnumSource
    void keysThatCollideOnceConvertedFailOrDropTheLaterEntry(Route route) {
        var old = save(route, """
                m:
                struct K { a: i32, b: i32 }
                var counts = [K { a: 1, b: 1 }: 10, K { a: 2, b: 1 }: 20, K { a: 1, b: 2 }: 30];
                """);
        var current = """
                m:
                struct K { a: i32 }
                var counts: Map<K, i32> = [:];
                export fn show() -> string { return "${counts.length} ${counts[K { a: 1 }]} ${counts[K { a: 2 }]}"; }
                """;
        assertUnresolved(
                old,
                mismatch -> mismatch instanceof Mismatch.FieldMissing ? Resolution.drop() : Resolution.fail(),
                current,
                "the value at 'm.counts' was rejected: two of its keys are equal once converted");

        var restored = restore(old, _ -> Resolution.drop(), current);

        assertThat(restored.call("m", "show")).isEqualTo("2 10 20");
    }

    /// X7: the keys of a map whose key type was renamed are indexed again, and found by the current type.
    @ParameterizedTest
    @EnumSource
    void keysOfARenamedTypeKeepTheirEntries(Route route) {
        var old = save(route, "m: struct K { a: i32 }\nvar byK = [K { a: 1 }: 1, K { a: 2 }: 2];");
        var current = """
                m:
                struct L { a: i32 }
                var byK: Map<L, i32> = [:];
                export fn show() -> string { return "${byK.length} ${byK[L { a: 2 }]}"; }
                """;

        var restored = restore(old, _ -> Resolution.rename("m.L"), current);

        assertThat(restored.call("m", "show")).isEqualTo("2 2");
    }

    // Variants and types.

    @ParameterizedTest
    @EnumSource
    void aMissingVariantFailsByDefaultIfASavedValueUsesItAndMayBeRenamed(Route route) {
        var old = save(route, "m: enum S { A, B { w: i32, h: i32 }, U }\nvar s = [S.A, S.B { w: 2, h: 3 }];");
        var current = """
                m:
                enum S { A, C { h: i32, w: i32 }, V }
                var s: List<S> = [];
                export fn show() -> string {
                    var text = "";
                    for var v in s { text += match v { S.A => "a ", S.C { h, w } => "c ${w} ${h} ", S.V => "v " }; }
                    return text;
                }
                """;
        var recorder = new Recorder(_ -> Resolution.fail());
        assertUnresolved(old, recorder, current, "'m.S' has no variant 'B' in the current code");
        assertThat(recorder.asked).containsExactly(new Mismatch.VariantMissing("m.S", "B"));

        var renamed = restore(old, _ -> Resolution.rename("C"), current);

        assertThat(renamed.call("m", "show")).isEqualTo("a c 2 3 ");
        assertThat(renamed.report()).containsExactly(new Mismatch.VariantMissing("m.S", "B"));
    }

    @ParameterizedTest
    @EnumSource
    void aMissingTypeFailsByDefaultAndMayBeRenamedEverywhereItIsMentioned(Route route) {
        var old = save(route, """
                m:
                struct P { x: i32 }
                var p = P { x: 2 };
                var ps = [P { x: 3 }, P { x: 4 }];
                var maybe = Some(P { x: 5 });
                var byP = [P { x: 6 }: 7];
                """);
        var current = """
                m:
                struct Q { x: i32 }
                var p = Q { x: 0 };
                var ps: List<Q> = [];
                var maybe: Option<Q> = None;
                var byP: Map<Q, i32> = [:];
                export fn show() -> string {
                    let m = match maybe { Some(q) => q.x, None => 0 };
                    return "${p.x} ${ps[1].x} ${m} ${byP[Q { x: 6 }]}";
                }
                """;
        assertUnresolved(old, Migration.DEFAULT, current, "type 'm.P' is not in the current code");

        var renamed = restore(old, _ -> Resolution.rename("m.Q"), current);

        assertThat(renamed.call("m", "show")).isEqualTo("2 4 5 7");
    }

    /// Amendment 55: a missing type may be gone (`drop`); each holder whose saved type mentions it is then asked
    /// about its own type change, a variable, a field, a collection's element and a map's key alike, and none of
    /// its values is kept.
    @ParameterizedTest
    @EnumSource
    void aGoneTypeAsksEachHolderThatMentionsIt(Route route) {
        var old = save(route, """
                m:
                struct P { x: i32 }
                struct H { p: P, n: i32 }
                var p = P { x: 2 };
                var h = H { p: P { x: 3 }, n: 4 };
                var ps = [P { x: 3 }];
                var byP = [P { x: 6 }: 7];
                var keep = 5;
                """);
        var current = """
                m:
                struct H { p: i32, n: i32 }
                var p = 1;
                var h = H { p: 0, n: 0 };
                var ps: List<i32> = [9];
                var byP: Map<i32, i32> = [:];
                var keep = 0;
                export fn show() -> string {
                    return "${p} ${h.p} ${h.n} ${ps.length} ${byP.length} ${keep}";
                }
                """;
        var recorder = new Recorder(
                mismatch -> mismatch instanceof Mismatch.TypeMissing ? Resolution.drop() : Resolution.reset());

        var reset = restore(old, recorder, current);

        assertThat(reset.call("m", "show")).isEqualTo("1 0 4 1 0 5");
        assertThat(recorder.asked)
                .containsExactly(
                        new Mismatch.TypeMissing("m.P"),
                        new Mismatch.VariableTypeChanged("m", "p", "m.P", "i32"),
                        new Mismatch.VariableTypeChanged("m", "ps", "List<m.P>", "List<i32>"),
                        new Mismatch.VariableTypeChanged("m", "byP", "Map<m.P, i32>", "Map<i32, i32>"),
                        new Mismatch.FieldTypeChanged("m.H", "p", "m.P", "i32"));
        assertThat(reset.report()).isEqualTo(recorder.asked);
        assertUnresolved(old, Migration.DEFAULT, current, "type 'm.P' is not in the current code");
        assertUnresolved(
                old,
                mismatch -> mismatch instanceof Mismatch.TypeMissing ? Resolution.drop() : Resolution.fail(),
                current,
                "module 'm': variable 'p' was of type 'm.P' and is now of type 'i32'",
                "module 'm': variable 'ps' was of type 'List<m.P>' and is now of type 'List<i32>'",
                "module 'm': variable 'byP' was of type 'Map<m.P, i32>' and is now of type 'Map<i32, i32>'",
                "field 'm.H.p' was of type 'm.P' and is now of type 'i32'");
    }

    /// A gone type's value is never converted, even where the holder's own type is a scalar a converter takes.
    @Test
    void aValueOfAGoneTypeIsNeverConverted() {
        var engine = metering.builder().build();
        var bytes = save("m: var boss: Item? = null;");
        var current = "m: var boss = 3;\nexport fn show() -> i32 { return boss; }";
        Migration converting =
                mismatch -> mismatch instanceof Mismatch.TypeMissing ? Resolution.drop() : Resolution.convert(_ -> 8);

        assertUnresolved(
                engine,
                SchemaEvolutionTest::noHost,
                bytes,
                converting,
                new String[] {current},
                "module 'm': variable 'boss' was of type 'Item?' and is now of type 'i32' (not accepted: convert(…) is"
                        + " no answer to it)");
    }

    /// A gone type in a variant's payload asks about the variant's field, which takes its type's zero value.
    @ParameterizedTest
    @EnumSource
    void aGoneTypeInAVariantsPayloadAsksAboutTheField(Route route) {
        var old = save(route, "m: struct P { x: i32 }\nenum S { A, B(P) }\nvar s = S.B(P { x: 1 });");
        var current = """
                m: enum S { A, B(i32) }
                var s = S.A;
                export fn show() -> i32 { return match s { S.B(n) => n + 10, S.A => -1 }; }
                """;
        var recorder = new Recorder(
                mismatch -> mismatch instanceof Mismatch.TypeMissing ? Resolution.drop() : Resolution.reset());

        var reset = restore(old, recorder, current);

        assertThat(reset.call("m", "show")).isEqualTo(10);
        assertThat(recorder.asked)
                .containsExactly(
                        new Mismatch.TypeMissing("m.P"), new Mismatch.FieldTypeChanged("m.S.B", "0", "m.P", "i32"));
    }

    /// A saved lambda capturing a value of a gone type binds to no current lambda: its value may be made
    /// unavailable, and the captured value is not kept.
    @ParameterizedTest
    @EnumSource
    void aLambdaCapturingAGoneTypeIsMissing(Route route) {
        var old = save(route, """
                m:
                struct P { x: i32 }
                fn make(p: P) -> fn() -> i32 { return fn() => p.x; }
                var f = make(P { x: 4 });
                """);
        var current = """
                m:
                fn make(n: i32) -> fn() -> i32 { return fn() => n; }
                var f = make(1);
                export fn call() -> i32 { return f(); }
                """;
        var recorder = new Recorder(
                mismatch -> mismatch instanceof Mismatch.TypeMissing ? Resolution.drop() : Resolution.unavailable());

        var restored = restore(old, recorder, current);

        assertUnavailable(restored, "m", "call");
        assertThat(recorder.asked)
                .containsExactly(
                        new Mismatch.TypeMissing("m.P"),
                        new Mismatch.FunctionMissing("m.make", "fn(m.P) -> fn() -> i32", "has another type", "m.f"),
                        new Mismatch.FunctionMissing(
                                "m.make.<lambda>", "fn() -> i32", "is not in the current code", "m.f"));
        assertThat(restored.retired()).isEqualTo(retired(route, "m.make.<lambda>", "fn() -> i32", NOT_IN_THE_CODE));
    }

    @ParameterizedTest
    @EnumSource
    void aStructThatBecameASumTypeChangesItsHoldersTypes(Route route) {
        var old = save(route, "m: struct P { x: i32 }\nvar p = P { x: 2 };");
        var current =
                "m: enum P { A, B }\nvar p = P.B;\nexport fn show() -> i32 { return match p { P.A => 1, P.B => 2 }; }";
        assertUnresolved(
                old, Migration.DEFAULT, current, "module 'm': variable 'p' was of type 'm.P' and is now of type 'm.P'");

        var reset = restore(old, _ -> Resolution.reset(), current);

        assertThat(reset.call("m", "show")).isEqualTo(2);
    }

    /// X3: `string` widens to `string?` without asking.
    @ParameterizedTest
    @EnumSource
    void aStringWidensToANullableString(Route route) {
        var old = save(route, "m: struct P { name: string }\nvar p = P { name: \"a\" };\nvar s = \"b\";");

        var restored = restore(old, Migration.DEFAULT, """
                m:
                struct P { name: string? }
                var p = P { name: null };
                var s: string? = null;
                export fn show() -> string {
                    return match p.name { null => "-", n => n } + match s { null => "-", t => t };
                }
                """);

        assertThat(restored.call("m", "show")).isEqualTo("ab");
        assertThat(restored.report()).isEmpty();
    }

    // Modules.

    /// An added module is installed after the others, and its whole initialiser runs.
    @ParameterizedTest
    @EnumSource
    void anAddedModuleIsInstalledAndItsInitialiserRuns(Route route) {
        var old = save(route, "m: export var x = 4;\nexport fn bump() { x += 1; }");

        var restored = restore(
                old,
                Migration.DEFAULT,
                "m: export var x = 0;\nexport fn bump() { x += 1; }",
                "added: import m;\nvar y = m.x * 10;\nprint(\"added ${y}\");\nexport fn get() -> i32 { return y; }");

        assertThat(printed).containsExactly("added 40");
        assertThat(restored.call("added", "get")).isEqualTo(40);
        assertThat(restored.report()).isEmpty();
    }

    /// X8: a dropped module's subscriptions are cancelled, also those another module holds handles to.
    @Test
    void aMissingModuleFailsByDefaultAndMayBeDroppedWithItsSubscriptionsOrRenamed() {
        var keep = """
                keep:
                var held: List<Subscription> = [];
                export fn hold(s: Subscription) -> i32 { held.add(s); return held.length; }
                export fn cancelAll() { for var s in held { s.cancel(); } }
                """;
        var gone = "import keep;\nvar n = keep.hold(events.hit.subscribe(fn(x: i32) => print(\"gone ${x}\")));\n"
                + "export fn count() -> i32 { return n; }";
        var bytes = save(keep, "gone: " + gone);
        assertUnresolved(
                engine,
                SchemaEvolutionTest::noHost,
                bytes,
                Migration.DEFAULT,
                modules(keep),
                "module 'gone' is not in the current code");

        var dropped = restore(
                engine,
                SchemaEvolutionTest::noHost,
                bytes,
                _ -> Resolution.drop(),
                keep,
                "added: print(\"added runs\");");
        dropped.vm().raise("hit", 1);
        dropped.call("keep", "cancelAll");
        var renamed = restore(
                engine, SchemaEvolutionTest::noHost, bytes, _ -> Resolution.rename("moved"), keep, "moved: " + gone);
        renamed.vm().raise("hit", 2);
        // The renamed module's variable keeps its saved value: its initialiser would add a second handle.
        assertThat(renamed.call("moved", "count")).isEqualTo(1);

        assertThat(printed).containsExactly("added runs", "gone 2");
        assertThat(dropped.report()).containsExactly(new Mismatch.ModuleMissing("gone"));
    }

    /// A renamed module's types are renamed with it: its saved values keep their types (design 9.4).
    @Test
    void aRenamedModulesTypesAreItsTypesUnderTheNewName() {
        var bytes = save("old: struct P { x: i32 }\nvar p = P { x: 7 };");

        var renamed = restore(
                bytes,
                _ -> Resolution.rename("moved"),
                "moved: struct P { x: i32 }\nvar p = P { x: 0 };\nexport fn x() -> i32 { return p.x; }");

        assertThat(renamed.call("moved", "x")).isEqualTo(7);
        assertThat(renamed.report()).containsExactly(new Mismatch.ModuleMissing("old"));
    }

    // Functions: the rows of named functions, lambdas and declared handlers (FunctionBindingTest has B2's rules).
    // A reload also reports each old slot it retires, whose values Java may hold (plan refinement 2).

    /// Returns what the report of a reload on `route` lists of the old slot of `function`, of type `type`,
    /// retired for `reason`; a restore has no old slots.
    private static List<Mismatch> retired(Route route, String function, String type, String reason) {
        return route == Route.RELOAD
                ? List.of(new Mismatch.FunctionMissing(function, type, reason, HELD_BY_JAVA))
                : List.of();
    }

    private static void assertUnavailable(Restored restored, String module, String function) {
        assertThatThrownBy(() -> restored.call(module, function))
                .isInstanceOfSatisfying(
                        ScriptTrap.class, trap -> assertThat(trap.kind()).isEqualTo(TrapKind.FUNCTION_UNAVAILABLE));
    }

    /// B6: a missing named function fails by default; `rename` binds it to another function of its type, as
    /// `rebind` does its values; `unavailable` makes its values trap; `cancel` cancels the subscriptions it
    /// handles and makes its other values trap.
    @ParameterizedTest
    @EnumSource
    void aMissingNamedFunctionFailsByDefaultAndMayBeRenamedReboundMadeUnavailableOrCancelled(Route route) {
        var old = save(route, """
                m: fn onHit(n: i32) { print("hit ${n}"); }
                var f: fn(i32) = onHit;
                var s = events.hit.subscribe(onHit);
                """);
        var current = """
                m: fn handle(n: i32) { print("handled ${n}"); }
                fn other(n: i32) { print("other ${n}"); }
                var f: fn(i32) = handle;
                var s = events.hit.subscribe(handle);
                export fn call() { f(1); }
                """;
        var missing = new Mismatch.FunctionMissing("m.onHit", "fn(i32)", "is not in the current code", "m.f");
        assertUnresolved(old, Migration.DEFAULT, current, missing.description());

        var renamed = restore(old, _ -> Resolution.rename("handle"), current);
        renamed.call("m", "call");
        renamed.vm().raise("hit", 2);
        var rebound = restore(old, _ -> Resolution.rebind("m", "other"), current);
        rebound.call("m", "call");
        rebound.vm().raise("hit", 2);
        var unavailable = restore(old, _ -> Resolution.unavailable(), current);
        var cancelled = restore(old, _ -> Resolution.cancel(), current);
        cancelled.vm().raise("hit", 3);

        assertThat(printed).containsExactly("handled 1", "handled 2", "other 1", "other 2");
        assertUnavailable(unavailable, "m", "call");
        assertUnavailable(cancelled, "m", "call");
        for (var restored : List.of(renamed, rebound, unavailable, cancelled)) {
            assertThat(restored.report()).containsExactly(missing);
            assertThat(restored.retired()).isEqualTo(retired(route, "m.onHit", "fn(i32)", NOT_IN_THE_CODE));
        }
    }

    /// B1: a named function whose type changed is missing as of another type; its values may be rebound to a
    /// function of the saved type, or made unavailable, though a function of their identity exists.
    @ParameterizedTest
    @EnumSource
    void aNamedFunctionWhoseTypeChangedIsMissingAndMayBeReboundOrMadeUnavailable(Route route) {
        var old = save(route, "m: fn scale(n: i32) -> i32 { return n * 2; }\nvar f: fn(i32) -> i32 = scale;");
        var current = """
                m: fn scale(n: f32) -> f32 { return n * 2.0; }
                fn keep(n: i32) -> i32 { return n * 3; }
                var f: fn(i32) -> i32 = keep;
                export fn call() -> i32 { return f(2); }
                """;
        assertUnresolved(
                old,
                Migration.DEFAULT,
                current,
                "function 'm.scale' of type 'fn(i32) -> i32' has another type, held at 'm.f'");

        var rebound = restore(old, _ -> Resolution.rebind("m", "keep"), current);
        var unavailable = restore(old, _ -> Resolution.unavailable(), current);

        assertThat(rebound.call("m", "call")).isEqualTo(6);
        assertUnavailable(unavailable, "m", "call");
        for (var restored : List.of(rebound, unavailable)) {
            assertThat(restored.retired()).isEqualTo(retired(route, "m.scale", "fn(i32) -> i32", LAYOUT_CHANGED));
        }
    }

    /// B2, B6: a lambda without a match fails by default and accepts the answers of a missing function but
    /// `rename`, which only named functions accept.
    @ParameterizedTest
    @EnumSource
    void aMissingLambdaFailsByDefaultAndMayBeReboundMadeUnavailableOrCancelled(Route route) {
        var old = save(route, """
                m: fn make(k: i32) -> fn(i32) { return fn(n: i32) => print("made ${n + k}"); }
                var f = make(1);
                var s = events.hit.subscribe(f);
                """);
        var current = """
                m: fn make(k: i32) -> fn(i32) { let j = k; return fn(n: i32) => print("new ${n + j}"); }
                fn fallback(n: i32) { print("fallback ${n}"); }
                var f = make(0);
                var s = events.hit.subscribe(f);
                export fn call() { f(1); }
                """;
        var missing = new Mismatch.FunctionMissing("m.make.<lambda>", "fn(i32)", "is not in the current code", "m.f");
        assertUnresolved(old, Migration.DEFAULT, current, missing.description());
        assertUnresolved(
                old,
                _ -> Resolution.rename("fallback"),
                current,
                missing.description() + " (not accepted: rename(\"fallback\") is no answer to it)");

        var rebound = restore(old, _ -> Resolution.rebind("m", "fallback"), current);
        rebound.call("m", "call");
        rebound.vm().raise("hit", 2);
        var unavailable = restore(old, _ -> Resolution.unavailable(), current);
        var cancelled = restore(old, _ -> Resolution.cancel(), current);
        cancelled.vm().raise("hit", 3);

        assertThat(printed).containsExactly("fallback 1", "fallback 2");
        assertUnavailable(unavailable, "m", "call");
        assertUnavailable(cancelled, "m", "call");
        assertThat(rebound.report()).containsExactly(missing);
        for (var restored : List.of(rebound, unavailable, cancelled)) {
            assertThat(restored.retired()).isEqualTo(retired(route, "m.make.<lambda>", "fn(i32)", NOT_IN_THE_CODE));
        }
    }

    /// B2: an edited lambda is a substitution; `DEFAULT` accepts a unique one and reports it; `unavailable`
    /// answers it too, and `fail` leaves it unresolved.
    @ParameterizedTest
    @EnumSource
    void anEditedLambdaIsAUniqueSubstitutionThatMayBeMadeUnavailable(Route route) {
        var old = save(route, "m: var s = events.hit.subscribe(fn(n: i32) => print(\"old ${n}\"));");
        var current = """
                m: var s = events.hit.subscribe(fn(n: i32) => print("new ${n}"));
                var f: fn(f32) = fn(n: f32) => print("f ${n}");
                """;
        var substitution = new Mismatch.LambdaSubstituted(
                "m.<module initialiser>.<lambda>#1", "m.<module initialiser>.<lambda>#1", true);
        assertUnresolved(old, _ -> Resolution.fail(), current, substitution.description());

        var accepted = restore(old, Migration.DEFAULT, current);
        accepted.vm().raise("hit", 1);
        var unavailable = restore(old, _ -> Resolution.unavailable(), current);

        assertThat(printed).containsExactly("new 1");
        assertThat(accepted.report()).containsExactly(substitution);
        assertThat(unavailable.report()).containsExactly(substitution);
        // A value of the old lambda that Java holds traps: its slot binds by exact identity (amendment 66).
        for (var restored : List.of(accepted, unavailable)) {
            assertThat(restored.retired())
                    .isEqualTo(retired(route, "m.<module initialiser>.<lambda>", "fn(i32)", NOT_IN_THE_CODE));
        }
    }

    /// Declared handlers are registered from the code: an added one runs, a removed one is gone, an edited one
    /// runs its new body; nothing is asked.
    @ParameterizedTest
    @EnumSource
    void declaredHandlersAreRegisteredFromTheCode(Route route) {
        var old = save(route, """
                m: on hit(n: i32) { print("removed ${n}"); }
                on hit(n: i32) { print("old ${n}"); }
                """);
        var restored = restore(old, Migration.DEFAULT, """
                m: on hit(n: i32) { print("edited ${n}"); }
                on hit(n: i32) { print("added ${n}"); }
                """);

        restored.vm().raise("hit", 1);

        assertThat(printed).containsExactly("edited 1", "added 1");
        assertThat(restored.report()).isEmpty();
    }

    // Publications.

    /// The publication row: the global definitions come from the current code on both routes, a path kept,
    /// changed, removed or added; a value of a path the code still publishes with its type binds to the VM's
    /// value of the path, and a published variable takes its saved value.
    @ParameterizedTest
    @EnumSource(Route.class)
    void publicationsComeFromTheCurrentCode(Route route) {
        var old = save(route, """
                m: export global fn bonus(x: i32) -> i32 { return x + 1; }
                export global fn gone() -> i32 { return 0; }
                export global fn changed() -> i32 { return 1; }
                export global var level = 2;
                """, """
                u: import m;
                var f = bonus;
                export fn show() -> string { return "${f(1)} ${level}"; }
                """);

        var restored = restore(old, Migration.DEFAULT, """
                m: export global fn bonus(x: i32) -> i32 { return x + 10; }
                export global fn changed() -> f32 { return 1.5; }
                export global fn added() -> i32 { return 3; }
                export global var level = 9;
                """, """
                u: import m;
                var f = bonus;
                export fn show() -> string { return "${f(1)} ${level}"; }
                """);

        assertThat(restored.report()).isEmpty();
        assertThat(restored.call("u", "show")).isEqualTo("11 2");
        assertThat(restored.vm().evaluate("bonus(2) + added()")).isEqualTo(15);
        assertThat(restored.vm().evaluate("changed()")).isEqualTo(1.5f);
        assertThatThrownBy(() -> restored.vm().evaluate("gone()")).isInstanceOf(CompilationException.class);
    }

    // Events, codecs, enum constants.

    @Test
    void anEventActiveSubscriptionsUseFailsByDefaultAndMayBeCancelledOrRenamed() {
        var saved = "m: fn onHit(x: i32) { print(\"hit ${x}\"); }\nvar handle = events.hit.subscribe(onHit);";
        var bytes = save(saved);
        var withoutEvent = metering.builder().build();
        var otherTypes = metering.builder().declareEvent("hit", ScriptType.F32).build();
        var renamedEvent =
                metering.builder().declareEvent("strike", ScriptType.I32).build();
        var current = "m: fn onHit(x: i32) { print(\"hit ${x}\"); }\nvar handle = events.strike.subscribe(onHit);";

        assertUnresolved(
                withoutEvent,
                SchemaEvolutionTest::noHost,
                bytes,
                Migration.DEFAULT,
                modules("m: fn onHit(x: i32) {}\nvar handle = 0;"),
                "module 'm': variable 'handle' was of type 'Subscription' and is now of type 'i32'",
                "event 'hit' is not declared");
        assertUnresolved(
                otherTypes,
                SchemaEvolutionTest::noHost,
                bytes,
                mismatch -> mismatch instanceof Mismatch.VariableTypeChanged ? Resolution.reset() : Resolution.fail(),
                modules("m: fn onHit(x: i32) {}\nvar handle = 0;"),
                "event 'hit' has other parameter types");
        var cancelled = restore(
                withoutEvent,
                SchemaEvolutionTest::noHost,
                bytes,
                mismatch -> mismatch instanceof Mismatch.VariableTypeChanged ? Resolution.reset() : Resolution.cancel(),
                "m: fn onHit(x: i32) {}\nvar handle = 0;\nexport fn get() -> i32 { return handle; }");
        var renamed =
                restore(renamedEvent, SchemaEvolutionTest::noHost, bytes, _ -> Resolution.rename("strike"), current);
        renamed.vm().raise("strike", 4);

        assertThat(cancelled.call("m", "get")).isEqualTo(0);
        assertThat(cancelled.report()).hasSize(2);
        assertThat(printed).containsExactly("hit 4");
    }

    /// Codecs go by name (K1): an engine that saves `Item` with another codec has no codec `item`.
    @Test
    void aMissingCodecFailsByDefaultAndMayBeReplaced() {
        var bytes = save("m: var it = item(7);\nvar its = [it, it];");
        var withoutCodec = metering.builder()
                .declareClass(SaveFixtures.Item.class)
                .declareCodec("thing", SaveFixtures.Item.class, new SaveFixtures.ItemCodec())
                .defineFunction("item", SaveFixtures.ItemSource.class, SaveFixtures.Item::new)
                .build();
        var current = "m: var it = item(0);\nvar its: List<Item> = [];\n"
                + "export fn show() -> i32 { return it.id() + its[1].id(); }";
        assertUnresolved(
                withoutCodec,
                SchemaEvolutionTest::noHost,
                bytes,
                Migration.DEFAULT,
                modules(current),
                "no codec named 'item' for the value at 'm.it'");

        var replaced = restore(
                withoutCodec,
                SchemaEvolutionTest::noHost,
                bytes,
                _ -> Resolution.replace(new SaveFixtures.Item(3)),
                current);

        assertThat(replaced.call("m", "show")).isEqualTo(6);
        assertThat(replaced.report()).hasSize(1);
    }

    /// K2: a codec whose read fails rejects the value at its path; `replace` answers it.
    @Test
    void aCodecThatFailsToReadRejectsTheValueWhichMayBeReplaced() {
        var bytes = save("m: var it = item(7);");
        var failing = metering.builder()
                .declareClass(SaveFixtures.Item.class)
                .declareCodec("item", SaveFixtures.Item.class, new ValueCodec<SaveFixtures.Item>() {
                    @Override
                    public void write(SaveFixtures.Item value, DataOutput output) throws IOException {
                        output.writeInt(value.id());
                    }

                    @Override
                    public SaveFixtures.Item read(DataInput input) throws IOException {
                        var id = input.readInt();
                        if (id == 7) {
                            throw new IOException("unreadable");
                        }
                        return new SaveFixtures.Item(id);
                    }
                })
                .defineFunction("item", SaveFixtures.ItemSource.class, SaveFixtures.Item::new)
                .build();
        var current = "m: var it = item(0);\nexport fn show() -> i32 { return it.id(); }";
        assertUnresolved(
                failing,
                SchemaEvolutionTest::noHost,
                bytes,
                Migration.DEFAULT,
                modules(current),
                "the value at 'm.it' was rejected: the codec threw java.io.IOException: unreadable");

        var replaced = restore(
                failing,
                SchemaEvolutionTest::noHost,
                bytes,
                _ -> Resolution.replace(new SaveFixtures.Item(9)),
                current);

        assertThat(replaced.call("m", "show")).isEqualTo(9);
    }

    @Test
    void aMissingEnumConstantFailsByDefaultAndMayBeReplaced() {
        var bytes = save("m: var d = Direction.SOUTH;\nvar ds = [Direction.NORTH, Direction.SOUTH];");
        var otherConstants = metering.builder()
                .declareClass(TimeUnit.class, declaration -> declaration.name("Direction"))
                .build();
        var current = "m: var d = Direction.SECONDS;\nvar ds: List<Direction> = [];\n"
                + "export fn show() -> bool { return d == Direction.DAYS && ds[1] == Direction.DAYS; }";
        assertUnresolved(
                otherConstants,
                SchemaEvolutionTest::noHost,
                bytes,
                Migration.DEFAULT,
                modules(current),
                "enum 'Direction' has no constant 'SOUTH' (value at 'm.d')",
                "enum 'Direction' has no constant 'NORTH' (value at 'm.ds[0]')");

        var replaced = restore(
                otherConstants, SchemaEvolutionTest::noHost, bytes, _ -> Resolution.replace(TimeUnit.DAYS), current);

        assertThat(replaced.call("m", "show")).isEqualTo(true);
    }

    /// X3: a Java value a host replaces with `null` is checked at each position that holds it, as a value of
    /// another class is: `null` where the type is not nullable is rejected, and replacing that with `null` again
    /// is not possible. For a missing codec, a codec that fails to read, and a missing enum constant.
    @Test
    void aNullReplacementOfAJavaValueIsRefusedWhereTheTypeIsNotNullable() {
        var items = save("m: var it = item(7);\nvar its = [it];");
        var withoutCodec = metering.builder()
                .declareClass(SaveFixtures.Item.class)
                .defineFunction("item", SaveFixtures.ItemSource.class, SaveFixtures.Item::new)
                .build();
        var failing = metering.builder()
                .declareClass(SaveFixtures.Item.class)
                .declareCodec("item", SaveFixtures.Item.class, new ValueCodec<SaveFixtures.Item>() {
                    @Override
                    public void write(SaveFixtures.Item value, DataOutput output) throws IOException {
                        output.writeInt(value.id());
                    }

                    @Override
                    public SaveFixtures.Item read(DataInput input) throws IOException {
                        throw new IOException("unreadable");
                    }
                })
                .defineFunction("item", SaveFixtures.ItemSource.class, SaveFixtures.Item::new)
                .build();
        var current = "m: var it = item(0);\nvar its: List<Item> = [];";
        var refusedItem =
                " was rejected: null is not a be.imgn.script.SaveFixtures$Item (not accepted: replace(null) is"
                        + " not possible: the value is not a scalar host value of its type)";
        for (var engine : List.of(withoutCodec, failing)) {
            assertUnresolved(
                    engine,
                    SchemaEvolutionTest::noHost,
                    items,
                    _ -> Resolution.replace(null),
                    modules(current),
                    "the value at 'm.its[0]'" + refusedItem,
                    "the value at 'm.it'" + refusedItem);
        }
        var directions = save("m: var d = Direction.SOUTH;");
        var otherConstants = metering.builder()
                .declareClass(TimeUnit.class, declaration -> declaration.name("Direction"))
                .build();
        assertUnresolved(
                otherConstants,
                SchemaEvolutionTest::noHost,
                directions,
                _ -> Resolution.replace(null),
                modules("m: var d = Direction.SECONDS;"),
                "the value at 'm.d' was rejected: null is not a java.util.concurrent.TimeUnit (not accepted:"
                        + " replace(null) is not possible: the value is not a scalar host value of its type)");

        var nullable = restore(
                otherConstants,
                SchemaEvolutionTest::noHost,
                directions,
                _ -> Resolution.replace(null),
                "m: var d: Direction? = null;\nexport fn show() -> bool { return d == null; }");

        assertThat(nullable.call("m", "show")).isEqualTo(true);
    }

    // Host arrays.

    @Test
    void aSavedHostArrayMustStillBeSavedBoundLongEnoughAndOfTheSameColumns() {
        var saving = builder()
                .declareHostArray("speeds", ScriptType.F32)
                .saveHostArray("speeds")
                .build();
        var bytes = save(saving, vm -> vm.hostArray("speeds").bind(2, new float[] {1.5f, 2.5f}), "m: var x = 1;");
        var notDeclared = builder().build();
        var notSaved = builder().declareHostArray("speeds", ScriptType.F32).build();
        var otherKind = builder()
                .declareHostArray("speeds", ScriptType.I32)
                .saveHostArray("speeds")
                .build();
        var host = new float[] {9f, 9f, 9f};

        assertUnresolved(
                notDeclared,
                SchemaEvolutionTest::noHost,
                bytes,
                Migration.DEFAULT,
                modules("m: var x = 1;"),
                "host array 'speeds': the engine declares no such host array");
        assertUnresolved(
                notSaved,
                vm -> vm.hostArray("speeds").bind(2, new float[2]),
                bytes,
                Migration.DEFAULT,
                modules("m: var x = 1;"),
                "host array 'speeds': the engine does not save it");
        assertUnresolved(
                otherKind,
                vm -> vm.hostArray("speeds").bind(2, new int[2]),
                bytes,
                Migration.DEFAULT,
                modules("m: var x = 1;"),
                "host array 'speeds': column 'value' is now of another kind");
        assertUnresolved(
                saving,
                vm -> vm.hostArray("speeds").bind(1, new float[1]),
                bytes,
                Migration.DEFAULT,
                modules("m: var x = 1;"),
                "host array 'speeds': it is bound to arrays of 1 elements, fewer than the 2 saved");
        var dropped = restore(
                notSaved, vm -> vm.hostArray("speeds").bind(3, host), bytes, _ -> Resolution.drop(), "m: var x = 1;");
        var kept = restore(
                saving,
                vm -> vm.hostArray("speeds").bind(1, new float[] {0f, 0f, 7f}),
                bytes,
                Migration.DEFAULT,
                "m: var x = 1;");

        assertThat(dropped.vm().hostArray("speeds").length()).isEqualTo(3);
        assertThat(host).containsExactly(9f, 9f, 9f);
        assertThat(kept.vm().hostArray("speeds").length()).isEqualTo(2);
        assertThat(kept.vm().evaluate("speeds[0] + speeds[1]")).isEqualTo(4f);
    }

    /// Columns match by name: a column the save lacks keeps the host's contents.
    @Test
    void aHostArrayColumnTheSaveLacksKeepsTheHostsContents() {
        var saving = builder()
                .declareHostArray("stats", ScriptType.I32)
                .saveHostArray("stats")
                .build();
        var bytes = save(saving, vm -> vm.hostArray("stats").bind(1, new int[] {4}), "m: var x = 1;");
        var wider = metering.builder()
                .declareStruct(SaveFixtures.Stats.class)
                .declareHostArray("stats", ScriptType.of(SaveFixtures.Stats.class))
                .saveHostArray("stats")
                .build();
        assertUnresolved(
                wider,
                vm -> vm.hostArray("stats").bind(1, new int[] {0}, new float[] {0.5f}),
                bytes,
                Migration.DEFAULT,
                modules("m: var x = 1;"),
                "host array 'stats': the current element type has no column 'value'");
    }

    // A failure after the switch.

    /// The initialisers of the variables a resolution reset run in a reload's phase 3, after the switch: one that
    /// traps rolls the reload back (design 11.5), every kind of handle then working as before, whereas a mismatch
    /// left unresolved fails before anything changes.
    @Test
    void aResetVariableWhoseInitialiserTrapsRollsTheReloadBack() {
        var vm = engine.newVm(_ -> {});
        var gold = vm.defineVariable("gold", ScriptType.I32, 3);
        vm.loadAll(sources("m: var x = 1;\nvar hp = 5;\nexport fn get() -> i32 { return x + hp; }"));
        var get = vm.function("m", "get", IntSupplier.class);
        var random = vm.random();
        var save = vm.save();
        var slots = VmInvariants.slotsOf(vm);

        assertThatThrownBy(() -> vm.reload(
                        sources("m: var x = 1;\nvar hp = f32(1 / (x - 1));\nexport fn get() -> i32 { return x; }"),
                        _ -> Resolution.reset()))
                .isInstanceOf(ScriptTrap.class);

        assertThat(vm.save()).isEqualTo(save);
        VmInvariants.checkAfterReload(vm, slots);
        assertThat(get.getAsInt()).isEqualTo(6);
        assertThat(vm.call("m", "get")).isEqualTo(6);
        assertThat(vm.evaluate("1")).isEqualTo(1);
        assertThat(gold.getInt()).isEqualTo(3);
        random.seed(3);
        vm.reload(sources("m: var x = 1;\nvar hp = 5;\nexport fn get() -> i32 { return x + hp * 2; }"));
        assertThat(get.getAsInt()).isEqualTo(11);
        VmInvariants.check(vm);
    }

    // Answers that would break type safety.

    /// No answer of the migration makes a value of one type enter a holder of another: a converter's result of
    /// the wrong type, a rename or rebind to a variable, field or function of another type, and an answer the
    /// mismatch does not accept all leave the mismatch unresolved, on both routes.
    @ParameterizedTest
    @EnumSource
    void answersThatWouldChangeAValuesTypeAreRefused(Route route) {
        var variables = save(route, "m: var hp = 5;");
        assertUnresolved(
                variables,
                _ -> Resolution.convert(_ -> "five"),
                "m: var hp = 0.5;",
                "the value at 'm.hp' was rejected: the converter returned a value that is not an f32"
                        + " (not accepted: convert(…) is no answer to it)");
        assertUnresolved(
                variables,
                _ -> Resolution.rename("name"),
                "m: var name = \"\";",
                "module 'm': variable 'hp' was of type 'i32' and is now of type 'string'"
                        + " (not accepted: rename(\"name\") is no answer to it)");
        var fields = save(route, "m: struct P { x: i32 }\nvar p = P { x: 2 };");
        assertUnresolved(
                fields,
                _ -> Resolution.rename("y"),
                "m: struct P { y: string }\nvar p = P { y: \"\" };",
                "field 'm.P.x' was of type 'i32' and is now of type 'string'"
                        + " (not accepted: rename(\"y\") is no answer to it)");
        assertUnresolved(
                fields,
                _ -> Resolution.rename("m.Q"),
                "m: struct Q { x: f32 }\nvar p = Q { x: 0.0 };",
                "field 'm.P.x' was of type 'i32' and is now of type 'f32'"
                        + " (not accepted: rename(\"m.Q\") is no answer to it)");
        var functions = save(route, "m: fn f(n: i32) -> i32 { return n; }\nvar g: fn(i32) -> i32 = f;");
        var current = "m: fn h(n: f32) -> f32 { return n; }\nvar g: fn(i32) -> i32 = fn(n: i32) => n;";
        assertUnresolved(
                functions,
                _ -> Resolution.rename("h"),
                current,
                "function 'm.f' of type 'fn(i32) -> i32' is not in the current code, held at 'm.g'"
                        + " (not accepted: rename(\"h\") names a function of another type)");
        assertUnresolved(
                functions,
                _ -> Resolution.rebind("m", "h"),
                current,
                "function 'm.f' of type 'fn(i32) -> i32' is not in the current code, held at 'm.g'"
                        + " (not accepted: rebind(\"m\", \"h\") names a function of another type)");
        assertUnresolved(
                functions,
                _ -> Resolution.accept(),
                current,
                "function 'm.f' of type 'fn(i32) -> i32' is not in the current code, held at 'm.g'"
                        + " (not accepted: accept() is no answer to it)");
    }

    /// A lambda whose captured struct changed its layout binds to the current lambda of the same fingerprint,
    /// its captured value converted to the new layout, which the new code reads.
    @ParameterizedTest
    @EnumSource
    void aLambdaCapturingAStructWhoseLayoutChangedReadsTheConvertedCapture(Route route) {
        var old = save(route, """
                m: struct Damage { amount: i32 }
                fn make(d: Damage) -> fn() -> i32 { return fn() => d.amount; }
                var f = make(Damage { amount: 4 });
                """);

        var restored = restore(old, Migration.DEFAULT, """
                m: struct Damage { kind: string = "fire", amount: i32 }
                fn make(d: Damage) -> fn() -> i32 { return fn() => d.amount; }
                var f = make(Damage { amount: 0 });
                export fn call() -> i32 { return f(); }
                """);

        assertThat(restored.call("m", "call")).isEqualTo(4);
        assertThat(restored.report()).isEmpty();
        assertThat(restored.retired()).isEqualTo(retired(route, "m.make.<lambda>", "fn() -> i32", LAYOUT_CHANGED));
    }

    // Every unresolved mismatch at once.

    @Test
    void everyUnresolvedMismatchIsReportedTogetherInTheMatchersOrder() {
        var bytes = save(engine, vm -> vm.defineVariable("player.gold", ScriptType.I32, 1), "gone: var a = 1;", """
                m:
                struct P { x: i32, y: i32 }
                enum S { A, B }
                var hp = 5;
                var p = P { x: 1, y: 2 };
                var s = S.B;
                var t = 1;
                var it = item(1);
                """);
        var current = """
                m:
                struct P { x: i32 }
                enum S { A }
                var p = P { x: 0 };
                var s = S.A;
                var t = "";
                var it = item(1);
                """;
        var withoutCodec = metering.builder()
                .declareClass(SaveFixtures.Item.class)
                .defineFunction("item", SaveFixtures.ItemSource.class, SaveFixtures.Item::new)
                .build();

        assertUnresolved(
                withoutCodec,
                SchemaEvolutionTest::noHost,
                bytes,
                Migration.DEFAULT,
                modules(current),
                "module 'gone' is not in the current code",
                "module 'm': variable 'hp' of type 'i32' is not in the current code",
                "host variable 'player.gold' of type 'i32' is not defined",
                "module 'm': variable 't' was of type 'i32' and is now of type 'string'",
                "'m.P' has no field 'y' in the current code",
                "'m.S' has no variant 'B' in the current code",
                "no codec named 'item' for the value at 'm.it'");
    }
    /// The mismatches a reload can meet, each left unresolved, are reported together in the matcher's order, by
    /// a reload as by a restore.
    @ParameterizedTest
    @EnumSource
    void everyUnresolvedMismatchAReloadCanMeetIsReportedTogether(Route route) {
        var old = save(route, "a: var x = 1;", """
                m:
                struct P { x: i32, y: i32 }
                enum S { A, B }
                fn f(n: i32) -> i32 { return n; }
                var hp = 5;
                var p = P { x: 1, y: 2 };
                var s = S.B;
                var t = 1;
                var g: fn(i32) -> i32 = f;
                var h = fn() => print("old");
                """);
        var current = """
                m:
                struct P { x: i32 }
                enum S { A }
                var p = P { x: 0 };
                var s = S.A;
                var t = "";
                var g: fn(i32) -> i32 = fn(n: i32) => n;
                var h = fn() => print("new");
                """;

        assertUnresolved(
                old,
                _ -> Resolution.fail(),
                modules("a: var x = 1;", current),
                "module 'm': variable 'hp' of type 'i32' is not in the current code",
                "module 'm': variable 't' was of type 'i32' and is now of type 'string'",
                "'m.P' has no field 'y' in the current code",
                "'m.S' has no variant 'B' in the current code",
                "function 'm.f' of type 'fn(i32) -> i32' is not in the current code, held at 'm.g'",
                "lambda 'm.<module initialiser>.<lambda>#1' is bound to the edited lambda"
                        + " 'm.<module initialiser>.<lambda>#2'");
    }

    // Coroutines (milestone 10 design 6.4).

    @ParameterizedTest
    @EnumSource
    void anEditedCoroutineFunctionFailsByDefaultAndMayBeCancelledOrReset(Route route) {
        var old = save(route, """
                m:
                coroutine fn walk(n: i32) {
                    while true {
                        wait next;
                        print("old ${n}");
                    }
                }
                start walk(1);
                start walk(2);
                """);
        var current = """
                m:
                coroutine fn walk(n: i32) {
                    wait next;
                    print("new ${n}");
                }
                """;
        assertUnresolved(old, Migration.DEFAULT, current, "coroutine 'm.walk' was edited");

        var cancelled = restore(old, _ -> Resolution.cancel(), current);
        cancelled.vm().advance(FRAME);
        assertThat(printed).isEmpty();
        var reset = restore(old, _ -> Resolution.reset(), current);
        reset.vm().advance(FRAME);
        reset.vm().advance(FRAME);

        assertThat(cancelled.report()).containsExactly(new Mismatch.CoroutineChanged("m.walk", "was edited"));
        assertThat(reset.report()).containsExactly(new Mismatch.CoroutineChanged("m.walk", "was edited"));
        assertThat(printed).containsExactly("new 1", "new 2");
        VmInvariants.check(cancelled.vm());
        VmInvariants.check(reset.vm());
    }

    /// A coroutine function whose parameters changed, or that the current code lacks, accepts only `cancel`: a
    /// reset could not hand it its parameters. Its coroutines' waiters are cancelled with them.
    @ParameterizedTest
    @EnumSource
    void aCoroutineFunctionWithOtherParametersOrNoneAcceptsOnlyCancel(Route route) {
        var old = save(route, """
                m:
                coroutine fn walk(n: i32) {
                    wait 10.0;
                }
                coroutine fn gone() {
                    wait 10.0;
                }
                coroutine fn watch(c: Coroutine) {
                    wait c;
                    print("watched");
                }
                start watch(start walk(1));
                start gone();
                """);
        var current = """
                m:
                coroutine fn walk(s: string) {
                    wait 10.0;
                }
                coroutine fn watch(c: Coroutine) {
                    wait c;
                    print("watched");
                }
                """;
        assertUnresolved(
                old,
                _ -> Resolution.reset(),
                current,
                "coroutine 'm.walk' has other parameter types (not accepted: reset() is no answer to it)",
                "coroutine 'm.gone' is not in the current code (not accepted: reset() is no answer to it)");

        var cancelled = restore(old, _ -> Resolution.cancel(), current);
        cancelled.vm().advance(FRAME);

        assertThat(cancelled.report())
                .containsExactly(
                        new Mismatch.CoroutineChanged("m.walk", "has other parameter types"),
                        new Mismatch.CoroutineChanged("m.gone", "is not in the current code"));
        assertThat(printed).isEmpty();
        assertThat(VmInvariants.liveCoroutines(cancelled.vm())).isZero();
    }

    @ParameterizedTest
    @EnumSource
    void aThousandCoroutinesOfOneEditedFunctionMakeOneQuestion(Route route) {
        var old = save(route, """
                m:
                coroutine fn walk(n: i32) {
                    wait next;
                }
                for i in 0..1000 {
                    start walk(i);
                }
                """);
        var current = "m: coroutine fn walk(n: i32) { wait next; wait next; }";
        var recorder = new Recorder(_ -> Resolution.reset());

        var restored = restore(old, recorder, current);

        assertThat(recorder.asked).containsExactly(new Mismatch.CoroutineChanged("m.walk", "was edited"));
        assertThat(VmInvariants.liveCoroutines(restored.vm())).isEqualTo(1000);
    }

    /// A callee whose result type changed edits the fingerprint of the coroutine that waits on it, though its
    /// text is the same: both are mismatches, which a migration resolves, never a crash.
    @ParameterizedTest
    @EnumSource
    void aCalleeOfAnotherResultTypeIsAMismatchOfItsCaller(Route route) {
        var old = save(route, """
                lib:
                export coroutine fn child() -> i32 {
                    wait next;
                    return 1;
                }
                """, """
                m:
                import lib;
                coroutine fn owner() {
                    let r = wait lib.child();
                    print(r);
                }
                start owner();
                """);
        var lib = """
                lib:
                export coroutine fn child() -> string {
                    wait next;
                    return "one";
                }
                """;
        var m = """
                m:
                import lib;
                coroutine fn owner() {
                    let r = wait lib.child();
                    print(r);
                }
                """;
        assertUnresolved(
                old,
                Migration.DEFAULT,
                modules(lib, m),
                "coroutine 'lib.child' has another result type",
                "coroutine 'm.owner' was edited");

        var reset = restore(
                old,
                mismatch -> ((Mismatch.CoroutineChanged) mismatch).coroutine().equals("m.owner")
                        ? Resolution.reset()
                        : Resolution.cancel(),
                lib,
                m);
        reset.vm().advance(FRAME);
        reset.vm().advance(FRAME);
        reset.vm().advance(FRAME);

        assertThat(printed).containsExactly("one");
    }

    /// A reset owner restarts and abandons its join: its owned child, of a function the current code lacks, is
    /// cancelled without cancelling the owner; an owned child that is unchanged is cancelled by the reset.
    @ParameterizedTest
    @EnumSource
    void aResetOwnerAbandonsItsOwnedChild(Route route) {
        var old = save(route, """
                m:
                coroutine fn removed() -> i32 {
                    wait next;
                    return 1;
                }
                coroutine fn kept() -> i32 {
                    wait next;
                    print("kept finished");
                    return 2;
                }
                coroutine fn owner() {
                    let r = wait removed();
                    print(r);
                }
                coroutine fn other() {
                    let r = wait kept();
                    print(r);
                }
                start owner();
                start other();
                """);
        var current = """
                m:
                coroutine fn kept() -> i32 {
                    wait next;
                    print("kept finished");
                    return 2;
                }
                coroutine fn owner() {
                    wait next;
                    print("owner again");
                }
                coroutine fn other() {
                    wait next;
                    print("other again");
                }
                """;

        var restored = restore(
                old,
                mismatch -> ((Mismatch.CoroutineChanged) mismatch).reason().equals("was edited")
                        ? Resolution.reset()
                        : Resolution.cancel(),
                current);
        restored.vm().advance(FRAME);
        restored.vm().advance(FRAME);

        assertThat(restored.report())
                .containsExactlyInAnyOrder(
                        new Mismatch.CoroutineChanged("m.owner", "was edited"),
                        new Mismatch.CoroutineChanged("m.other", "was edited"),
                        new Mismatch.CoroutineChanged("m.removed", "is not in the current code"));
        assertThat(printed).containsExactly("owner again", "other again");
        assertThat(VmInvariants.liveCoroutines(restored.vm())).isZero();
    }

    /// A struct that gained a field of a type with a default value converts the values coroutines hold in their
    /// frames as it converts the module's variables, without a question; the coroutine goes on with the converted
    /// value.
    @ParameterizedTest
    @EnumSource
    void aFrameVariableOfAStructThatGainedAFieldIsConverted(Route route) {
        var old = save(route, """
                m:
                struct P { x: i32 }
                var keep = P { x: 0 };
                fn make() -> P {
                    return P { x: 4 };
                }
                fn show(p: P) {
                    print("${p.x}");
                }
                coroutine fn hold() {
                    let p = make();
                    wait next;
                    show(p);
                }
                start hold();
                """);
        var current = """
                m:
                struct P { x: i32, y: i32 }
                var keep = P { x: 0, y: 0 };
                fn make() -> P {
                    return P { x: 4, y: 0 };
                }
                fn show(p: P) {
                    print("${p.x} ${p.y}");
                }
                coroutine fn hold() {
                    let p = make();
                    wait next;
                    show(p);
                }
                """;

        var restored = restore(old, Migration.DEFAULT, current);
        restored.vm().advance(FRAME);

        assertThat(restored.report()).isEmpty();
        assertThat(printed).containsExactly("4 0");
    }

    /// A module that started coroutines and that the restore drops (X8) leaves its coroutines cancelled; renamed,
    /// it keeps them running.
    @Test
    void theCoroutinesOfADroppedStartingModuleAreCancelledAndThoseOfARenamedOneGoOn() {
        var lib = """
                lib:
                export coroutine fn work() {
                    while true {
                        wait next;
                        print("working");
                    }
                }
                """;
        var bytes = save(lib, "starter: import lib;\nstart lib.work();");

        var dropped = restore(bytes, _ -> Resolution.drop(), lib);
        dropped.vm().advance(FRAME);
        assertThat(printed).isEmpty();
        assertThat(VmInvariants.liveCoroutines(dropped.vm())).isZero();
        var renamed = restore(bytes, _ -> Resolution.rename("boot"), lib, "boot: import lib;");
        renamed.vm().advance(FRAME);

        assertThat(dropped.report()).containsExactly(new Mismatch.ModuleMissing("starter"));
        assertThat(renamed.report()).containsExactly(new Mismatch.ModuleMissing("starter"));
        assertThat(printed).containsExactly("working");
        assertThat(VmInvariants.liveCoroutines(renamed.vm())).isEqualTo(1);
    }

    /// How the state of an old version of the code meets the current code.
    enum Route {
        /// The old code's VM is saved, and its save restored into a new VM with the current code.
        RESTORE,
        /// The current code is reloaded into the old code's live VM.
        RELOAD
    }

    /// The old version of a row's code, and how its state meets the current code.
    ///
    /// @param route how the state meets the current code
    /// @param modules the old modules, `name: text` each
    private record Old(Route route, List<String> modules) {

        String[] sources() {
            return modules.toArray(String[]::new);
        }
    }

    /// A VM restored or reloaded, and the report of the restore or reload.
    ///
    /// @param vm the VM
    /// @param report the mismatches resolved otherwise than by `fail`
    /// @param retired the report's entries of the slots a reload retired, which may be held by Java
    private record Restored(Vm vm, List<Mismatch> report, List<Mismatch> retired) {

        @Nullable
        Object call(String module, String function) {
            return vm.call(module, function);
        }
    }

    /// A hook that answers each mismatch with `answer` and records what it was asked.
    private static final class Recorder implements Migration {

        private final Function<Mismatch, Resolution> answer;
        private final List<Mismatch> asked = new ArrayList<>();

        Recorder(Function<Mismatch, Resolution> answer) {
            this.answer = answer;
        }

        @Override
        public Resolution resolve(Mismatch mismatch) {
            asked.add(mismatch);
            return answer.apply(mismatch);
        }
    }
}
