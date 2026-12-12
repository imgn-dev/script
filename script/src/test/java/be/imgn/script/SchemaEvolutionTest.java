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
import java.util.function.Consumer;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/// Schema evolution through `vm.restore` (milestone 7 design 9.2, 16.3): each row of the table,
/// saved with one version of the code and restored with another, with its default outcome (the exact
/// [StateMismatchException], several reported together, the VM left usable) and each resolution it accepts,
/// observed in the restored VM: its values read through the modules' exported functions or the host's handles,
/// its invariants, and a save of it that restores again into the same bytes.
class SchemaEvolutionTest {

    private static final Engine ENGINE = builder().build();

    private final List<String> printed = new ArrayList<>();

    /// Declares nothing on `vm`: the host of the cases without host definitions.
    private static void noHost(Vm vm) {}

    private static Engine.Builder builder() {
        return Engine.builder()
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

    private static byte[] save(String... modules) {
        return save(ENGINE, SchemaEvolutionTest::noHost, modules);
    }

    /// Restores `bytes` into a new VM of `engine` that `host` prepared, with `modules`, under `migration`;
    /// checks the VM's invariants, and that its save restores again into a VM that saves the same bytes.
    private Restored restore(Engine engine, Consumer<Vm> host, byte[] bytes, Migration migration, String... modules) {
        var vm = engine.newVm(printed::add);
        host.accept(vm);
        var report = vm.restore(SavedVm.parse(bytes), engine.compileAll(sources(modules), vm.definitions()), migration);
        VmInvariants.check(vm);
        var saved = vm.save();
        var again = engine.newVm(_ -> {});
        host.accept(again);
        assertThat(again.restore(
                        SavedVm.parse(saved),
                        engine.compileAll(sources(modules), again.definitions()),
                        _ -> Resolution.fail()))
                .isEmpty();
        VmInvariants.check(again);
        assertThat(again.save()).as("the save of the VM restored again").isEqualTo(saved);
        return new Restored(vm, report);
    }

    private Restored restore(byte[] bytes, Migration migration, String... modules) {
        return restore(ENGINE, SchemaEvolutionTest::noHost, bytes, migration, modules);
    }

    /// Restores as [#restore(Engine, Consumer, byte[], Migration, String...)] does, and checks that it fails
    /// with the unresolved mismatches `lines`, in order, the VM unchanged and usable.
    private void assertUnresolved(
            Engine engine, Consumer<Vm> host, byte[] bytes, Migration migration, String[] modules, String... lines) {
        var vm = engine.newVm(printed::add);
        host.accept(vm);
        var compiled = engine.compileAll(sources(modules), vm.definitions());
        var expected = new StringBuilder("the save does not match the current code (")
                .append(lines.length)
                .append(" unresolved):");
        for (var line : lines) {
            expected.append("\n  - ").append(line);
        }
        assertThatThrownBy(() -> vm.restore(SavedVm.parse(bytes), compiled, migration))
                .isInstanceOf(StateMismatchException.class)
                .hasMessage(expected.toString());
        VmInvariants.check(vm);
        assertThat(vm.evaluate("1 + 1")).isEqualTo(2);
    }

    private void assertUnresolved(byte[] bytes, Migration migration, String module, String... lines) {
        assertUnresolved(ENGINE, SchemaEvolutionTest::noHost, bytes, migration, new String[] {module}, lines);
    }

    private static String[] modules(String... modules) {
        return modules;
    }

    // Module variables.

    @Test
    void aMissingVariableFailsByDefaultAndMayBeDroppedOrRenamedWithoutItsInitialiser() {
        var bytes = save("m: var hp = 5;\nvar keep = 1;");
        var current = """
                m:
                fn noted(value: i32) -> i32 { print("initialised"); return value; }
                var health = noted(0);
                var keep = 2;
                export fn show() -> string { return "${health} ${keep}"; }
                """;
        assertUnresolved(
                bytes,
                Migration.DEFAULT,
                current,
                "module 'm': variable 'hp' of type 'i32' is not in the current code");

        var dropped = restore(bytes, _ -> Resolution.drop(), current);
        assertThat(printed).containsExactly("initialised");
        printed.clear();
        var renamed = restore(bytes, _ -> Resolution.rename("health"), current);

        assertThat(dropped.call("m", "show")).isEqualTo("0 1");
        assertThat(dropped.report()).containsExactly(new Mismatch.VariableMissing("m", "hp", "i32"));
        assertThat(renamed.call("m", "show")).isEqualTo("5 1");
        assertThat(printed).isEmpty();
    }

    @Test
    void aVariableWhoseTypeChangedFailsByDefaultAndMayBeResetOrConverted() {
        var bytes = save("m: var hp = 5;\nlet kept = 3;");
        var current = """
                m:
                fn noted() -> f32 { print("initialised"); return 0.5; }
                var hp = noted();
                var kept = 0;
                export fn show() -> string { return "${hp} ${kept}"; }
                """;
        assertUnresolved(
                bytes,
                Migration.DEFAULT,
                current,
                "module 'm': variable 'hp' was of type 'i32' and is now of type 'f32'");

        var reset = restore(bytes, _ -> Resolution.reset(), current);
        assertThat(printed).containsExactly("initialised");
        printed.clear();
        var converted = restore(bytes, _ -> Resolution.convert(value -> (Integer) value * 1.5f), current);

        assertThat(reset.call("m", "show")).isEqualTo("0.5 3");
        assertThat(converted.call("m", "show")).isEqualTo("7.5 3");
        assertThat(printed).isEmpty();
    }

    /// R2-m9: a converter's exception is a value rejected at its path, which `replace` may answer.
    @Test
    void aConverterThatThrowsIsAValueRejectedThatMayBeReplaced() {
        var bytes = save("m: var hp = 5;");
        var current = "m: var hp = 0.5;\nexport fn get() -> f32 { return hp; }";
        Function<Mismatch, Resolution> converting = mismatch -> Resolution.convert(_ -> {
            throw new IllegalStateException("boom");
        });
        assertUnresolved(
                bytes,
                mismatch -> mismatch instanceof Mismatch.VariableTypeChanged
                        ? converting.apply(mismatch)
                        : Resolution.fail(),
                current,
                "the value at 'm.hp' was rejected: the converter threw java.lang.IllegalStateException: boom");

        var replaced = restore(
                bytes,
                mismatch -> mismatch instanceof Mismatch.VariableTypeChanged
                        ? converting.apply(mismatch)
                        : Resolution.replace(2.5f),
                current);

        assertThat(replaced.call("m", "get")).isEqualTo(2.5f);
    }

    /// A reset variable's saved value is not restored, so what it alone held is never matched: here a function
    /// the code no longer has.
    @Test
    void aResetVariableDoesNotAskAboutWhatItsSavedValueHeld() {
        var bytes = save("m: fn twice(x: i32) -> i32 { return x * 2; }\nvar f = [twice];");
        var current = "m: var f = 1;\nexport fn get() -> i32 { return f; }";
        var asked = new Recorder(_ -> Resolution.reset());

        var reset = restore(bytes, asked, current);

        assertThat(reset.call("m", "get")).isEqualTo(1);
        assertThat(asked.asked)
                .containsExactly(new Mismatch.VariableTypeChanged("m", "f", "List<fn(i32) -> i32>", "i32"));
    }

    // Host variables whose values are saved.

    @Test
    void aSavedHostVariableTakesItsValueAndANewOneKeepsTheHosts() {
        var bytes = save(ENGINE, vm -> vm.defineVariable("player.gold", ScriptType.I32, 12), "m: var x = 1;");

        var restored = restore(
                ENGINE,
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
        var bytes = save(ENGINE, vm -> vm.defineVariable("player.gold", ScriptType.I32, 12), "m: var x = 1;");
        assertUnresolved(
                ENGINE,
                SchemaEvolutionTest::noHost,
                bytes,
                Migration.DEFAULT,
                modules("m: var x = 1;"),
                "host variable 'player.gold' of type 'i32' is not defined");

        var dropped = restore(ENGINE, SchemaEvolutionTest::noHost, bytes, _ -> Resolution.drop(), "m: var x = 1;");
        var renamed = restore(
                ENGINE,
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
        var bytes = save(ENGINE, vm -> vm.defineVariable("player.gold", ScriptType.I32, 12), "m: var x = 1;");
        Consumer<Vm> readOnly = vm -> vm.defineReadOnlyVariable("player.gold", ScriptType.I32, 1);
        Consumer<Vm> constant = vm -> vm.defineConstant("player.gold", ScriptType.I32, 2);
        Consumer<Vm> javaTyped = vm ->
                vm.defineVariable("player.gold", ScriptType.of(SaveFixtures.Item.class), new SaveFixtures.Item(3));

        assertUnresolved(
                ENGINE,
                readOnly,
                bytes,
                Migration.DEFAULT,
                modules("m: var x = 1;"),
                "host variable 'player.gold' of type 'i32' is now read-only");
        assertUnresolved(
                ENGINE,
                constant,
                bytes,
                Migration.DEFAULT,
                modules("m: var x = 1;"),
                "host variable 'player.gold' of type 'i32' is now a constant");
        assertUnresolved(
                ENGINE,
                javaTyped,
                bytes,
                Migration.DEFAULT,
                modules("m: var x = 1;"),
                "host variable 'player.gold' of type 'i32' is now of a Java type");
        var keptReadOnly = restore(ENGINE, readOnly, bytes, _ -> Resolution.drop(), "m: var x = 1;");
        var keptConstant = restore(ENGINE, constant, bytes, _ -> Resolution.drop(), "m: var x = 1;");
        var keptItem = restore(ENGINE, javaTyped, bytes, _ -> Resolution.drop(), "m: var x = 1;");

        assertThat(keptReadOnly.vm().evaluate("player.gold")).isEqualTo(1);
        assertThat(keptConstant.vm().evaluate("player.gold")).isEqualTo(2);
        assertThat(keptItem.vm().evaluate("player.gold.id()")).isEqualTo(3);
    }

    @Test
    void aSavedHostVariableWhoseTypeChangedFailsByDefaultAndMayKeepTheHostsValueOrConvert() {
        var bytes = save(
                ENGINE,
                vm -> vm.defineVariable(
                        "player.stats", ScriptType.of(SaveFixtures.Stats.class), new SaveFixtures.Stats(4, 1.5f)),
                "m: var x = 1;");
        Consumer<Vm> asFloat = vm -> vm.defineVariable("player.stats", ScriptType.F32, 0.25f);
        assertUnresolved(
                ENGINE,
                asFloat,
                bytes,
                Migration.DEFAULT,
                modules("m: var x = 1;"),
                "host variable 'player.stats' was of type 'Stats' and is now of type 'f32'");

        var reset = restore(ENGINE, asFloat, bytes, _ -> Resolution.reset(), "m: var x = 1;");
        var kept = restore(
                ENGINE,
                vm -> vm.defineVariable(
                        "player.stats", ScriptType.of(SaveFixtures.Stats.class), new SaveFixtures.Stats(0, 0f)),
                bytes,
                Migration.DEFAULT,
                "m: var x = 1;");

        assertThat(reset.vm().evaluate("player.stats")).isEqualTo(0.25f);
        assertThat(kept.vm().variable("player.stats").get()).isEqualTo(new SaveFixtures.Stats(4, 1.5f));
        var gold = save(ENGINE, vm -> vm.defineVariable("player.gold", ScriptType.I32, 12), "m: var x = 1;");
        var converted = restore(
                ENGINE,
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
        var bytes = save(ENGINE, saving, "m: var x = 1;");
        Consumer<Vm> asI32 = vm -> {
            vm.defineVariable("player.item", ScriptType.I32, 7);
            vm.defineVariable("player.kit", ScriptType.of(SaveFixtures.Stats.class), new SaveFixtures.Stats(1, 1f));
        };
        assertUnresolved(
                ENGINE,
                SchemaEvolutionTest::noHost,
                bytes,
                Migration.DEFAULT,
                modules("m: var x = 1;"),
                "host variable 'player.item' of type 'Item' is not defined",
                "host variable 'player.kit' of type 'Equipment' is not defined");
        assertUnresolved(
                ENGINE,
                asI32,
                bytes,
                _ -> Resolution.convert(value -> value),
                modules("m: var x = 1;"),
                "host variable 'player.item' was of type 'Item' and is now of type 'i32' (not accepted: convert(…) is"
                        + " no answer to it)",
                "host variable 'player.kit' was of type 'Equipment' and is now of type 'Stats' (not accepted:"
                        + " convert(…) is no answer to it)");

        var kept = restore(
                ENGINE,
                vm -> {
                    vm.defineVariable("player.item", item, new SaveFixtures.Item(5));
                    vm.defineVariable("player.kit", kit, new SaveFixtures.Equipment(new SaveFixtures.Item(6), 7));
                },
                bytes,
                Migration.DEFAULT,
                "m: var x = 1;");
        var reset = restore(ENGINE, asI32, bytes, _ -> Resolution.reset(), "m: var x = 1;");
        var dropped = restore(ENGINE, SchemaEvolutionTest::noHost, bytes, _ -> Resolution.drop(), "m: var x = 1;");
        var renamed = restore(
                ENGINE,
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

    @Test
    void anAddedFieldTakesItsDefaultOrItsZeroValue() {
        var bytes = save("m: struct P { x: i32 }\nvar p = P { x: 2 };");

        var restored = restore(bytes, Migration.DEFAULT, """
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
    @Test
    void anAddedFieldWithoutDefaultOrZeroValueFailsByDefaultAndMayBeReplacedByAScalar() {
        var bytes = save("m: struct P { x: i32 }\nvar p = P { x: 2 };");
        var withEnum = "m: enum S { A, B }\nstruct P { x: i32, s: S }\nvar p = P { x: 0, s: S.A };";
        assertUnresolved(
                bytes, Migration.DEFAULT, withEnum, "'m.P' has a new field 's' of type 'm.S' without a default");
        assertUnresolved(
                bytes,
                _ -> Resolution.replace(1),
                withEnum,
                "'m.P' has a new field 's' of type 'm.S' without a default (not accepted: replace(1) is not possible:"
                        + " the field takes a scalar host value of its type)");

        var replaced = restore(
                bytes,
                _ -> Resolution.replace(new SaveFixtures.Item(4)),
                "m: struct P { x: i32, it: Item }\nvar p = P { x: 0, it: item(1) };\n"
                        + "export fn show() -> i32 { return p.x * 10 + p.it.id(); }");
        var defaulted = restore(
                bytes,
                Migration.DEFAULT,
                "m: enum S { A, B }\nstruct P { x: i32, s: S = S.B }\nvar p = P { x: 0 };\n"
                        + "export fn show() -> i32 { return match p.s { S.A => 1, S.B => 2 }; }");

        assertThat(replaced.call("m", "show")).isEqualTo(24);
        assertThat(defaulted.call("m", "show")).isEqualTo(2);
    }

    @Test
    void aMissingFieldFailsByDefaultAndMayBeDroppedOrRenamed() {
        var bytes = save("m: struct P { x: i32, y: i32 }\nvar p = P { x: 2, y: 3 };\nvar ps = [P { x: 4, y: 5 }];");
        var current = """
                m:
                struct P { x: i32, z: i32 }
                var p = P { x: 0, z: 0 };
                var ps: List<P> = [];
                export fn show() -> string { return "${p.x} ${p.z} ${ps[0].x} ${ps[0].z}"; }
                """;
        assertUnresolved(bytes, Migration.DEFAULT, current, "'m.P' has no field 'y' in the current code");

        var dropped = restore(bytes, _ -> Resolution.drop(), current);
        var renamed = restore(bytes, _ -> Resolution.rename("z"), current);

        assertThat(dropped.call("m", "show")).isEqualTo("2 0 4 0");
        assertThat(renamed.call("m", "show")).isEqualTo("2 3 4 5");
        assertThat(renamed.report()).containsExactly(new Mismatch.FieldMissing("m.P", "y"));
    }

    @Test
    void aFieldWhoseTypeChangedFailsByDefaultAndMayBeResetOrConverted() {
        var bytes = save("m: struct P { x: i32, y: i32 = 1 }\nvar p = P { x: 2, y: 3 };");
        var current = """
                m:
                struct P { x: f32, y: string = "one" }
                var p = P { x: 0.0 };
                export fn show() -> string { return "${p.x} ${p.y}"; }
                """;
        assertUnresolved(
                bytes,
                Migration.DEFAULT,
                current,
                "field 'm.P.x' was of type 'i32' and is now of type 'f32'",
                "field 'm.P.y' was of type 'i32' and is now of type 'string'");

        var restored = restore(
                bytes,
                mismatch -> ((Mismatch.FieldTypeChanged) mismatch).field().equals("x")
                        ? Resolution.convert(value -> (Integer) value + 0.5f)
                        : Resolution.reset(),
                current);
        var zero = restore(
                bytes,
                _ -> Resolution.reset(),
                "m: struct P { x: f32, y: string }\nvar p = P { x: 1.0, y: \"a\" };\n"
                        + "export fn show() -> string { return \"${p.x} [${p.y}]\"; }");

        assertThat(restored.call("m", "show")).isEqualTo("2.5 one");
        assertThat(zero.call("m", "show")).isEqualTo("0.0 []");
    }

    /// R2-m7: a changed field of a sum type has no zero value to reset to.
    @Test
    void aChangedFieldOfASumTypeCannotBeReset() {
        var bytes = save("m: struct P { k: i32 }\nvar p = P { k: 2 };");

        assertUnresolved(
                bytes,
                _ -> Resolution.reset(),
                "m: enum S { A }\nstruct P { k: S }\nvar p = P { k: S.A };",
                "field 'm.P.k' was of type 'i32' and is now of type 'm.S' (not accepted: reset() is not possible: the"
                        + " field has no default and its type no zero value)");
    }

    @Test
    void aVariantsFieldsMatchByNameAndAMissingOneIsAFieldOfTheVariant() {
        var bytes = save("m: enum S { A, B { w: i32, h: i32 } }\nvar s = S.B { w: 2, h: 3 };");
        var current = """
                m:
                enum S { B { h: i32, d: i32 }, A }
                var s = S.A;
                export fn show() -> string { return match s { S.B { h, d } => "${h} ${d}", S.A => "a" }; }
                """;
        assertUnresolved(bytes, Migration.DEFAULT, current, "'m.S.B' has no field 'w' in the current code");

        var restored = restore(bytes, _ -> Resolution.drop(), current);

        assertThat(restored.call("m", "show")).isEqualTo("3 0");
    }

    /// X7: a conversion that makes two keys of a map equal fails, or drops the later entry.
    @Test
    void keysThatCollideOnceConvertedFailOrDropTheLaterEntry() {
        var bytes = save("""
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
                bytes,
                mismatch -> mismatch instanceof Mismatch.FieldMissing ? Resolution.drop() : Resolution.fail(),
                current,
                "the value at 'm.counts' was rejected: two of its keys are equal once converted");

        var restored = restore(bytes, _ -> Resolution.drop(), current);

        assertThat(restored.call("m", "show")).isEqualTo("2 10 20");
    }

    /// X7: the keys of a map whose key type was renamed are indexed again, and found by the current type.
    @Test
    void keysOfARenamedTypeKeepTheirEntries() {
        var bytes = save("m: struct K { a: i32 }\nvar byK = [K { a: 1 }: 1, K { a: 2 }: 2];");
        var current = """
                m:
                struct L { a: i32 }
                var byK: Map<L, i32> = [:];
                export fn show() -> string { return "${byK.length} ${byK[L { a: 2 }]}"; }
                """;

        var restored = restore(bytes, _ -> Resolution.rename("m.L"), current);

        assertThat(restored.call("m", "show")).isEqualTo("2 2");
    }

    // Variants and types.

    @Test
    void aMissingVariantFailsByDefaultIfASavedValueUsesItAndMayBeRenamed() {
        var bytes = save("m: enum S { A, B { w: i32, h: i32 }, U }\nvar s = [S.A, S.B { w: 2, h: 3 }];");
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
        assertUnresolved(bytes, recorder, current, "'m.S' has no variant 'B' in the current code");
        assertThat(recorder.asked).containsExactly(new Mismatch.VariantMissing("m.S", "B"));

        var renamed = restore(bytes, _ -> Resolution.rename("C"), current);

        assertThat(renamed.call("m", "show")).isEqualTo("a c 2 3 ");
        assertThat(renamed.report()).containsExactly(new Mismatch.VariantMissing("m.S", "B"));
    }

    @Test
    void aMissingTypeFailsByDefaultAndMayBeRenamedEverywhereItIsMentioned() {
        var bytes = save("""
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
        assertUnresolved(bytes, Migration.DEFAULT, current, "type 'm.P' is not in the current code");

        var renamed = restore(bytes, _ -> Resolution.rename("m.Q"), current);

        assertThat(renamed.call("m", "show")).isEqualTo("2 4 5 7");
    }

    /// Amendment 55: a missing type may be gone (`drop`); each holder whose saved type mentions it is then asked
    /// about its own type change, a variable, a field, a collection's element and a map's key alike, and none of
    /// its values is kept.
    @Test
    void aGoneTypeAsksEachHolderThatMentionsIt() {
        var bytes = save("""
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

        var reset = restore(bytes, recorder, current);

        assertThat(reset.call("m", "show")).isEqualTo("1 0 4 1 0 5");
        assertThat(recorder.asked)
                .containsExactly(
                        new Mismatch.TypeMissing("m.P"),
                        new Mismatch.VariableTypeChanged("m", "p", "m.P", "i32"),
                        new Mismatch.VariableTypeChanged("m", "ps", "List<m.P>", "List<i32>"),
                        new Mismatch.VariableTypeChanged("m", "byP", "Map<m.P, i32>", "Map<i32, i32>"),
                        new Mismatch.FieldTypeChanged("m.H", "p", "m.P", "i32"));
        assertThat(reset.report()).isEqualTo(recorder.asked);
        assertUnresolved(bytes, Migration.DEFAULT, current, "type 'm.P' is not in the current code");
        assertUnresolved(
                bytes,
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
        var engine = Engine.builder().build();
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
    @Test
    void aGoneTypeInAVariantsPayloadAsksAboutTheField() {
        var bytes = save("m: struct P { x: i32 }\nenum S { A, B(P) }\nvar s = S.B(P { x: 1 });");
        var current = """
                m: enum S { A, B(i32) }
                var s = S.A;
                export fn show() -> i32 { return match s { S.B(n) => n + 10, S.A => -1 }; }
                """;
        var recorder = new Recorder(
                mismatch -> mismatch instanceof Mismatch.TypeMissing ? Resolution.drop() : Resolution.reset());

        var reset = restore(bytes, recorder, current);

        assertThat(reset.call("m", "show")).isEqualTo(10);
        assertThat(recorder.asked)
                .containsExactly(
                        new Mismatch.TypeMissing("m.P"), new Mismatch.FieldTypeChanged("m.S.B", "0", "m.P", "i32"));
    }

    /// A saved lambda capturing a value of a gone type binds to no current lambda: its value may be made
    /// unavailable, and the captured value is not kept.
    @Test
    void aLambdaCapturingAGoneTypeIsMissing() {
        var bytes = save("""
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

        var restored = restore(bytes, recorder, current);

        assertUnavailable(restored, "m", "call");
        assertThat(recorder.asked)
                .containsExactly(
                        new Mismatch.TypeMissing("m.P"),
                        new Mismatch.FunctionMissing("m.make", "fn(m.P) -> fn() -> i32", "has another type", "m.f"),
                        new Mismatch.FunctionMissing(
                                "m.make.<lambda>", "fn() -> i32", "is not in the current code", "m.f"));
    }

    @Test
    void aStructThatBecameASumTypeChangesItsHoldersTypes() {
        var bytes = save("m: struct P { x: i32 }\nvar p = P { x: 2 };");
        var current =
                "m: enum P { A, B }\nvar p = P.B;\nexport fn show() -> i32 { return match p { P.A => 1, P.B => 2 }; }";
        assertUnresolved(
                bytes,
                Migration.DEFAULT,
                current,
                "module 'm': variable 'p' was of type 'm.P' and is now of type 'm.P'");

        var reset = restore(bytes, _ -> Resolution.reset(), current);

        assertThat(reset.call("m", "show")).isEqualTo(2);
    }

    /// X3: `string` widens to `string?` without asking.
    @Test
    void aStringWidensToANullableString() {
        var bytes = save("m: struct P { name: string }\nvar p = P { name: \"a\" };\nvar s = \"b\";");

        var restored = restore(bytes, Migration.DEFAULT, """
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
                ENGINE,
                SchemaEvolutionTest::noHost,
                bytes,
                Migration.DEFAULT,
                modules(keep),
                "module 'gone' is not in the current code");

        var dropped = restore(
                ENGINE,
                SchemaEvolutionTest::noHost,
                bytes,
                _ -> Resolution.drop(),
                keep,
                "added: print(\"added runs\");");
        dropped.vm().raise("hit", 1);
        dropped.call("keep", "cancelAll");
        var renamed = restore(
                ENGINE, SchemaEvolutionTest::noHost, bytes, _ -> Resolution.rename("moved"), keep, "moved: " + gone);
        renamed.vm().raise("hit", 2);
        // The renamed module's variable keeps its saved value: its initialiser would add a second handle.
        assertThat(renamed.call("moved", "count")).isEqualTo(1);

        assertThat(printed).containsExactly("added runs", "gone 2");
        assertThat(dropped.report()).containsExactly(new Mismatch.ModuleMissing("gone"));
    }

    // Functions: the rows of named functions, lambdas and declared handlers (FunctionBindingTest has B2's rules).

    private static void assertUnavailable(Restored restored, String module, String function) {
        assertThatThrownBy(() -> restored.call(module, function))
                .isInstanceOfSatisfying(
                        ScriptTrap.class, trap -> assertThat(trap.kind()).isEqualTo(TrapKind.FUNCTION_UNAVAILABLE));
    }

    /// B6: a missing named function fails by default; `rename` binds it to another function of its type, as
    /// `rebind` does its values; `unavailable` makes its values trap; `cancel` cancels the subscriptions it
    /// handles and makes its other values trap.
    @Test
    void aMissingNamedFunctionFailsByDefaultAndMayBeRenamedReboundMadeUnavailableOrCancelled() {
        var bytes = save("""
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
        assertUnresolved(bytes, Migration.DEFAULT, current, missing.description());

        var renamed = restore(bytes, _ -> Resolution.rename("handle"), current);
        renamed.call("m", "call");
        renamed.vm().raise("hit", 2);
        var rebound = restore(bytes, _ -> Resolution.rebind("m", "other"), current);
        rebound.call("m", "call");
        rebound.vm().raise("hit", 2);
        var unavailable = restore(bytes, _ -> Resolution.unavailable(), current);
        var cancelled = restore(bytes, _ -> Resolution.cancel(), current);
        cancelled.vm().raise("hit", 3);

        assertThat(printed).containsExactly("handled 1", "handled 2", "other 1", "other 2");
        assertUnavailable(unavailable, "m", "call");
        assertUnavailable(cancelled, "m", "call");
        for (var restored : List.of(renamed, rebound, unavailable, cancelled)) {
            assertThat(restored.report()).containsExactly(missing);
        }
    }

    /// B1: a named function whose type changed is missing as of another type; its values may be rebound to a
    /// function of the saved type, or made unavailable, though a function of their identity exists.
    @Test
    void aNamedFunctionWhoseTypeChangedIsMissingAndMayBeReboundOrMadeUnavailable() {
        var bytes = save("m: fn scale(n: i32) -> i32 { return n * 2; }\nvar f: fn(i32) -> i32 = scale;");
        var current = """
                m: fn scale(n: f32) -> f32 { return n * 2.0; }
                fn keep(n: i32) -> i32 { return n * 3; }
                var f: fn(i32) -> i32 = keep;
                export fn call() -> i32 { return f(2); }
                """;
        assertUnresolved(
                bytes,
                Migration.DEFAULT,
                current,
                "function 'm.scale' of type 'fn(i32) -> i32' has another type, held at 'm.f'");

        var rebound = restore(bytes, _ -> Resolution.rebind("m", "keep"), current);
        var unavailable = restore(bytes, _ -> Resolution.unavailable(), current);

        assertThat(rebound.call("m", "call")).isEqualTo(6);
        assertUnavailable(unavailable, "m", "call");
    }

    /// B2, B6: a lambda without a match fails by default and accepts the answers of a missing function but
    /// `rename`, which only named functions accept.
    @Test
    void aMissingLambdaFailsByDefaultAndMayBeReboundMadeUnavailableOrCancelled() {
        var bytes = save("""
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
        assertUnresolved(bytes, Migration.DEFAULT, current, missing.description());
        assertUnresolved(
                bytes,
                _ -> Resolution.rename("fallback"),
                current,
                missing.description() + " (not accepted: rename(\"fallback\") is no answer to it)");

        var rebound = restore(bytes, _ -> Resolution.rebind("m", "fallback"), current);
        rebound.call("m", "call");
        rebound.vm().raise("hit", 2);
        var unavailable = restore(bytes, _ -> Resolution.unavailable(), current);
        var cancelled = restore(bytes, _ -> Resolution.cancel(), current);
        cancelled.vm().raise("hit", 3);

        assertThat(printed).containsExactly("fallback 1", "fallback 2");
        assertUnavailable(unavailable, "m", "call");
        assertUnavailable(cancelled, "m", "call");
        assertThat(rebound.report()).containsExactly(missing);
    }

    /// B2: an edited lambda is a substitution; `DEFAULT` accepts a unique one and reports it; `unavailable`
    /// answers it too, and `fail` leaves it unresolved.
    @Test
    void anEditedLambdaIsAUniqueSubstitutionThatMayBeMadeUnavailable() {
        var bytes = save("m: var s = events.hit.subscribe(fn(n: i32) => print(\"old ${n}\"));");
        var current = """
                m: var s = events.hit.subscribe(fn(n: i32) => print("new ${n}"));
                var f: fn(f32) = fn(n: f32) => print("f ${n}");
                """;
        var substitution = new Mismatch.LambdaSubstituted(
                "m.<module initialiser>.<lambda>#1", "m.<module initialiser>.<lambda>#1", true);
        assertUnresolved(bytes, _ -> Resolution.fail(), current, substitution.description());

        var accepted = restore(bytes, Migration.DEFAULT, current);
        accepted.vm().raise("hit", 1);
        var unavailable = restore(bytes, _ -> Resolution.unavailable(), current);

        assertThat(printed).containsExactly("new 1");
        assertThat(accepted.report()).containsExactly(substitution);
        assertThat(unavailable.report()).containsExactly(substitution);
    }

    /// Declared handlers are registered from the code: an added one runs, a removed one is gone, an edited one
    /// runs its new body; nothing is asked.
    @Test
    void declaredHandlersAreRegisteredFromTheCode() {
        var bytes = save("""
                m: on hit(n: i32) { print("removed ${n}"); }
                on hit(n: i32) { print("old ${n}"); }
                """);
        var restored = restore(bytes, Migration.DEFAULT, """
                m: on hit(n: i32) { print("edited ${n}"); }
                on hit(n: i32) { print("added ${n}"); }
                """);

        restored.vm().raise("hit", 1);

        assertThat(printed).containsExactly("edited 1", "added 1");
        assertThat(restored.report()).isEmpty();
    }

    // Events, codecs, enum constants.

    @Test
    void anEventActiveSubscriptionsUseFailsByDefaultAndMayBeCancelledOrRenamed() {
        var saved = "m: fn onHit(x: i32) { print(\"hit ${x}\"); }\nvar handle = events.hit.subscribe(onHit);";
        var bytes = save(saved);
        var withoutEvent = Engine.builder().build();
        var otherTypes = Engine.builder().declareEvent("hit", ScriptType.F32).build();
        var renamedEvent =
                Engine.builder().declareEvent("strike", ScriptType.I32).build();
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
        var withoutCodec = Engine.builder()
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
        var failing = Engine.builder()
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
        var otherConstants = Engine.builder()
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
        var wider = Engine.builder()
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

    // Every unresolved mismatch at once.

    @Test
    void everyUnresolvedMismatchIsReportedTogetherInTheMatchersOrder() {
        var bytes = save(ENGINE, vm -> vm.defineVariable("player.gold", ScriptType.I32, 1), "gone: var a = 1;", """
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
        var withoutCodec = Engine.builder()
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

    /// A VM restored, and the report of the restore.
    ///
    /// @param vm the VM
    /// @param report the mismatches resolved otherwise than by `fail`
    private record Restored(Vm vm, List<Mismatch> report) {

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
