package be.imgn.script.internal.save.evolution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.Engine;
import be.imgn.script.Migration;
import be.imgn.script.Mismatch;
import be.imgn.script.Resolution;
import be.imgn.script.SaveFixtures;
import be.imgn.script.ScriptType;
import be.imgn.script.StateMismatchException;
import be.imgn.script.Vm;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.runtime.support.MapStorage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/// Decodes saves against changed code (milestone 7 design 9.2): each non-function outcome, its default, what the
/// migration hook may choose instead, an answer the mismatch does not accept, and the renames of 9.4.
class StateMatcherTest {

    private static final String HEADER = "the save does not match the current code (1 unresolved):\n  - ";

    private final Engine engine = Evolution.engine();

    private DetachedState decode(String saved, Migration migration, String current) {
        return Evolution.decode(engine, Evolution.save(engine, saved), migration, current);
    }

    private void assertFails(String saved, Migration migration, String current, String line) {
        assertThatThrownBy(() -> decode(saved, migration, current))
                .isInstanceOf(StateMismatchException.class)
                .hasMessage(HEADER + line);
    }

    @Test
    void unchangedCodeDecodesEveryValue() {
        var source = """
                m:
                struct P { x: i32, name: string }
                enum S { A, B(i32), C { w: f32 } }
                var hp = 5;
                var p = P { x: 2, name: "a" };
                var f = 1.5;
                var lit = true;
                var shapes = [S.A, S.B(3), S.C { w: 2.0 }];
                var counts = ["a": 1, "b": 2];
                var some = Some("x");
                """;

        var state = decode(source, Migration.DEFAULT, source);

        var values = Evolution.values(state, "m");
        assertThat(values.subList(0, 4)).containsExactly("hp[5]", "p[2, a]", "f[1.5]", "lit[true]");
        assertThat(values.get(6)).isEqualTo("some[0, x]");
        assertThat(state.report()).isEmpty();
    }

    @Test
    void aMissingModuleFailsByDefault() {
        assertFails("m: var hp = 5;", Migration.DEFAULT, "n: var x = 1;", "module 'm' is not in the current code");
    }

    @Test
    void aDroppedModuleIsLeftOut() {
        var recorder = new Recorder(_ -> Resolution.drop());

        var state = decode("m: var hp = 5;", recorder, "n: var x = 1;");

        assertThat(state.modules()).isEmpty();
        assertThat(state.report()).containsExactly(new Mismatch.ModuleMissing("m"));
    }

    @Test
    void aRenamedModuleTakesItsValues() {
        var state = decode("m: var hp = 5;", _ -> Resolution.rename("n"), "n: var hp = 1;");

        assertThat(Evolution.values(state, "n")).containsExactly("hp[5]");
    }

    @Test
    void aRenameToNoModuleIsNotAccepted() {
        assertFails(
                "m: var hp = 5;",
                _ -> Resolution.rename("zzz"),
                "n: var x = 1;",
                "module 'm' is not in the current code (not accepted: rename(\"zzz\") names no module of the current"
                        + " code)");
    }

    @Test
    void anAnswerTheMismatchDoesNotTakeIsNotAccepted() {
        assertFails(
                "m: var hp = 5;",
                _ -> Resolution.reset(),
                "n: var x = 1;",
                "module 'm' is not in the current code (not accepted: reset() is no answer to it)");
    }

    @Test
    void aNullAnswerIsNotAccepted() {
        assertFails(
                "m: var hp = 5;",
                answeringNull(),
                "n: var x = 1;",
                "module 'm' is not in the current code (not accepted: the migration answered null)");
    }

    @SuppressWarnings("NullAway")
    private static Migration answeringNull() {
        return _ -> null;
    }

    @Test
    void anExceptionFromTheHookPropagates() {
        var failure = new IllegalStateException("the hook failed");

        assertThatThrownBy(() -> decode(
                        "m: var hp = 5;",
                        _ -> {
                            throw failure;
                        },
                        "n: var x = 1;"))
                .isSameAs(failure);
    }

    @Test
    void aMissingVariableFailsByDefaultAndMayBeDroppedOrRenamed() {
        var saved = "m: var hp = 5;\nvar keep = 1;";
        assertFails(
                saved,
                Migration.DEFAULT,
                "m: var health = 0;\nvar keep = 2;",
                "module 'm': variable 'hp' of type 'i32' is not in the current code");

        var dropped = decode(saved, _ -> Resolution.drop(), "m: var health = 0;\nvar keep = 2;");
        var renamed = decode(saved, _ -> Resolution.rename("health"), "m: var health = 0;\nvar keep = 2;");

        assertThat(Evolution.values(dropped, "m")).containsExactly("keep[1]");
        assertThat(Evolution.values(renamed, "m")).containsExactly("health[5]", "keep[1]");
    }

    @Test
    void aRenameToAVariableTheSaveAlsoHasIsNotAccepted() {
        assertFails(
                "m: var hp = 5;\nvar keep = 1;",
                _ -> Resolution.rename("keep"),
                "m: var keep = 2;",
                "module 'm': variable 'hp' of type 'i32' is not in the current code (not accepted: rename(\"keep\")"
                        + " names a variable the save also has, or one another is renamed to)");
    }

    @Test
    void aNewVariableHasNoValueSoItsInitialiserRuns() {
        var state = decode("m: var hp = 5;", Migration.DEFAULT, "m: var hp = 0;\nvar added = 3;");

        assertThat(Evolution.values(state, "m")).containsExactly("hp[5]");
    }

    @Test
    void aVariableThatChangedLetToVarKeepsItsValue() {
        var state = decode("m: let hp = 5;", Migration.DEFAULT, "m: var hp = 0;");

        assertThat(Evolution.values(state, "m")).containsExactly("hp[5]");
    }

    @Test
    void aVariableWhoseTypeChangedFailsByDefaultAndMayBeResetOrConverted() {
        assertFails(
                "m: var hp = 5;",
                Migration.DEFAULT,
                "m: var hp = 0.5;",
                "module 'm': variable 'hp' was of type 'i32' and is now of type 'f32'");

        var reset = decode("m: var hp = 5;", _ -> Resolution.reset(), "m: var hp = 0.5;");
        var converted =
                decode("m: var hp = 5;", _ -> Resolution.convert(value -> (Integer) value * 1.5f), "m: var hp = 0.5;");

        assertThat(Evolution.values(reset, "m")).isEmpty();
        assertThat(Evolution.values(converted, "m")).containsExactly("hp[7.5]");
    }

    @Test
    void aConverterThatReturnsAWrongValueOrThrowsIsAValueRejected() {
        var wrongValue = new Recorder(mismatch ->
                mismatch instanceof Mismatch.VariableTypeChanged ? Resolution.convert(_ -> "text") : Resolution.fail());
        assertFails(
                "m: var hp = 5;",
                wrongValue,
                "m: var hp = 0.5;",
                "the value at 'm.hp' was rejected: the converter returned a value that is not an f32");
        assertThat(wrongValue.asked.getLast())
                .isEqualTo(new Mismatch.ValueRejected(
                        "m.hp", "the converter returned a value that is not an f32", "text"));

        assertFails(
                "m: var hp = 5;",
                mismatch -> mismatch instanceof Mismatch.VariableTypeChanged
                        ? Resolution.convert(_ -> {
                            throw new IllegalStateException("boom");
                        })
                        : Resolution.fail(),
                "m: var hp = 0.5;",
                "the value at 'm.hp' was rejected: the converter threw java.lang.IllegalStateException: boom");
    }

    @Test
    void theRejectionOfAConverterNamesTheCurrentTypeWithItsArticle() {
        Migration returnsAList = mismatch -> mismatch instanceof Mismatch.VariableTypeChanged
                ? Resolution.convert(_ -> List.of())
                : Resolution.fail();

        assertFails(
                "m: var hp = 0.5;",
                returnsAList,
                "m: var hp = 5;",
                "the value at 'm.hp' was rejected: the converter returned a value that is not an i32");
        assertFails(
                "m: var hp = 5;",
                returnsAList,
                "m: var hp = \"five\";",
                "the value at 'm.hp' was rejected: the converter returned a value that is not a string");
        assertFails(
                "m: var hp = 5;",
                returnsAList,
                "m: var hp = true;",
                "the value at 'm.hp' was rejected: the converter returned a value that is not a bool");
    }

    @Test
    void aRejectedValueMayBeReplaced() {
        var state = decode(
                "m: var hp = 5;",
                mismatch -> mismatch instanceof Mismatch.VariableTypeChanged
                        ? Resolution.convert(_ -> "text")
                        : Resolution.replace(2.5f),
                "m: var hp = 0.5;");

        assertThat(Evolution.values(state, "m")).containsExactly("hp[2.5]");
    }

    @Test
    void aMissingTypeFailsByDefaultAndMayBeRenamedEverywhereItIsMentioned() {
        var saved = """
                m:
                struct P { x: i32 }
                var p = P { x: 2 };
                var ps = [P { x: 3 }, P { x: 4 }];
                var maybe = Some(P { x: 5 });
                """;
        var current = """
                m:
                struct Q { x: i32 }
                var p = Q { x: 0 };
                var ps: List<Q> = [];
                var maybe: Option<Q> = None;
                """;
        assertFails(saved, Migration.DEFAULT, current, "type 'm.P' is not in the current code");

        var recorder = new Recorder(_ -> Resolution.rename("m.Q"));
        var state = decode(saved, recorder, current);

        var values = Evolution.values(state, "m");
        assertThat(values.getFirst()).isEqualTo("p[2]");
        assertThat(values.get(2)).isEqualTo("maybe[0, 5]");
        assertThat(recorder.asked).containsExactly(new Mismatch.TypeMissing("m.P"));
    }

    @Test
    void aStructThatBecameASumTypeChangesItsHoldersTypes() {
        assertFails(
                "m: struct P { x: i32 }\nvar p = P { x: 2 };",
                Migration.DEFAULT,
                "m: enum P { A }\nvar p = P.A;",
                "module 'm': variable 'p' was of type 'm.P' and is now of type 'm.P'");
    }

    @Test
    void aMissingFieldFailsByDefaultOncePerFieldAndMayBeDroppedOrRenamed() {
        var saved = """
                m:
                struct P { x: i32, y: i32 }
                var p = P { x: 2, y: 3 };
                var ps = [P { x: 4, y: 5 }, P { x: 6, y: 7 }];
                """;
        assertFails(
                saved,
                Migration.DEFAULT,
                "m: struct P { x: i32 }\nvar p = P { x: 0 };\nvar ps: List<P> = [];",
                "'m.P' has no field 'y' in the current code");

        var dropped = new Recorder(_ -> Resolution.drop());
        var droppedState = decode(saved, dropped, "m: struct P { x: i32 }\nvar p = P { x: 0 };\nvar ps: List<P> = [];");
        var renamed = decode(
                saved,
                _ -> Resolution.rename("z"),
                "m: struct P { z: i32, x: i32 }\nvar p = P { x: 0, z: 0 };\nvar ps: List<P> = [];");

        assertThat(dropped.asked).containsExactly(new Mismatch.FieldMissing("m.P", "y"));
        assertThat(Evolution.values(droppedState, "m").getFirst()).isEqualTo("p[2]");
        assertThat(Evolution.values(renamed, "m").getFirst()).isEqualTo("p[3, 2]");
    }

    @Test
    void anAddedFieldTakesItsDefaultOrItsZeroValue() {
        var state = decode("m: struct P { x: i32 }\nvar p = P { x: 2 };", Migration.DEFAULT, """
                m:
                struct P { x: i32, d: i32 = 7, n: i32, s: string, t: string?, o: Option<i32>, l: List<i32> }
                var p = P { x: 0, n: 0, s: "", t: null, o: None, l: [] };
                """);

        var value = state.modules().getFirst().variables().getFirst().scalars();
        assertThat(value).hasSize(8);
        assertThat(Arrays.asList(value).subList(0, 7)).containsExactly(2, 7, 0, "", null, 1, 0);
        assertThat(value[7]).isNotNull();
    }

    @Test
    void anAddedFieldWithoutDefaultOrZeroValueFailsByDefaultAndMayBeReplacedByAScalar() {
        var saved = "m: struct P { x: i32 }\nvar p = P { x: 2 };";
        var current = "m: enum S { A }\nstruct P { x: i32, s: S }\nvar p = P { x: 0, s: S.A };";
        assertFails(saved, Migration.DEFAULT, current, "'m.P' has a new field 's' of type 'm.S' without a default");
        assertFails(
                saved,
                _ -> Resolution.replace(3),
                current,
                "'m.P' has a new field 's' of type 'm.S' without a default (not accepted: replace(3) is not possible:"
                        + " the field takes a scalar host value of its type)");
        var item = new SaveFixtures.Item(4);
        var replaced = decode(
                saved,
                _ -> Resolution.replace(item),
                "m: struct P { x: i32, it: Item }\nvar p = P { x: 0, it: item(1) };");

        assertThat(replaced.modules().getFirst().variables().getFirst().scalars())
                .containsExactly(2, item);
    }

    @Test
    void aFieldWhoseTypeChangedFailsByDefaultAndMayBeResetOrConverted() {
        var saved = "m: struct P { x: i32, y: i32 = 1 }\nvar p = P { x: 2, y: 3 };";
        var current = "m: struct P { x: f32, y: string = \"one\" }\nvar p = P { x: 0.0 };";
        var recorder = new Recorder(_ -> Resolution.fail());
        assertThatThrownBy(() -> decode(saved, recorder, current)).isInstanceOf(StateMismatchException.class);
        assertThat(recorder.asked)
                .containsExactly(
                        new Mismatch.FieldTypeChanged("m.P", "x", "i32", "f32"),
                        new Mismatch.FieldTypeChanged("m.P", "y", "i32", "string"));

        var state = decode(
                saved,
                mismatch -> ((Mismatch.FieldTypeChanged) mismatch).field().equals("x")
                        ? Resolution.convert(value -> (Integer) value + 0.5f)
                        : Resolution.reset(),
                current);

        assertThat(Evolution.values(state, "m")).containsExactly("p[2.5, one]");
    }

    @Test
    void fieldsMatchByNameWhateverTheirOrder() {
        var state = decode(
                "m: struct P { x: i32, name: string }\nvar p = P { x: 2, name: \"a\" };",
                Migration.DEFAULT,
                "m: struct P { name: string, x: i32 }\nvar p = P { x: 0, name: \"\" };");

        assertThat(Evolution.values(state, "m")).containsExactly("p[a, 2]");
    }

    @Test
    void aMissingVariantFailsByDefaultOnlyIfASavedValueUsesItAndMayBeRenamed() {
        var saved = "m: enum S { A, B(i32), U }\nvar s = [S.A, S.B(3)];";
        var current = "m: enum S { A, C(i32) }\nvar s: List<S> = [];";
        var recorder = new Recorder(_ -> Resolution.fail());
        assertThatThrownBy(() -> decode(saved, recorder, current))
                .hasMessage(HEADER + "'m.S' has no variant 'B' in the current code");
        assertThat(recorder.asked).containsExactly(new Mismatch.VariantMissing("m.S", "B"));

        var state = decode(saved, _ -> Resolution.rename("C"), current);

        assertThat(state.report()).containsExactly(new Mismatch.VariantMissing("m.S", "B"));
    }

    @Test
    void variantsMatchByNameAndTheirFieldsByName() {
        var state = decode(
                "m: enum S { A, B { w: i32, h: i32 } }\nvar s = S.B { w: 2, h: 3 };",
                Migration.DEFAULT,
                "m: enum S { B { h: i32, w: i32, d: i32 }, A }\nvar s = S.A;");

        assertThat(Evolution.values(state, "m")).containsExactly("s[0, 3, 2, 0]");
    }

    @Test
    void aStringWidensToANullableStringWithoutAHook() {
        var state = decode(
                "m: struct P { name: string }\nvar p = P { name: \"a\" };\nvar s = \"b\";",
                Migration.DEFAULT,
                "m: struct P { name: string? }\nvar p = P { name: null };\nvar s: string? = null;");

        assertThat(Evolution.values(state, "m")).containsExactly("p[a]", "s[b]");
        assertThat(state.report()).isEmpty();
    }

    @Test
    void twoKeysOfAMapThatBecomeEqualAreAValueRejectedAndTheLaterOneMayBeDropped() {
        var saved = """
                m:
                struct K { a: i32, b: i32 }
                var counts = [K { a: 1, b: 1 }: 10, K { a: 2, b: 1 }: 20, K { a: 1, b: 2 }: 30];
                """;
        var current = "m: struct K { a: i32 }\nvar counts: Map<K, i32> = [:];";
        var recorder = new Recorder(
                mismatch -> mismatch instanceof Mismatch.FieldMissing ? Resolution.drop() : Resolution.fail());
        assertThatThrownBy(() -> decode(saved, recorder, current))
                .hasMessage(HEADER + "the value at 'm.counts' was rejected: two of its keys are equal once converted");

        var state = decode(saved, _ -> Resolution.drop(), current);

        var map = (MapStorage) state.modules().getFirst().variables().getFirst().scalars()[0];
        assertThat(map.entryCount()).isEqualTo(2);
        assertThat(map.intColumn(0)).startsWith(1, 2);
        assertThat(map.intColumn(1)).startsWith(10, 20);
    }

    @Test
    void theFourReasonsAHostVariableIsMissing() {
        var saving = Evolution.engineBuilder().build();
        var bytes = Evolution.save(saving, vm -> vm.defineVariable("player.gold", ScriptType.I32, 12), "m: var x = 1;");

        assertThat(hostMismatch(saving, bytes, _ -> {})).isEqualTo("is not defined");
        assertThat(hostMismatch(saving, bytes, vm -> vm.defineReadOnlyVariable("player.gold", ScriptType.I32, 1)))
                .isEqualTo("is now read-only");
        assertThat(hostMismatch(saving, bytes, vm -> vm.defineConstant("player.gold", ScriptType.I32, 1)))
                .isEqualTo("is now a constant");
        assertThat(hostMismatch(
                        saving,
                        bytes,
                        vm -> vm.defineVariable(
                                "player.gold", ScriptType.of(SaveFixtures.Item.class), new SaveFixtures.Item(1))))
                .isEqualTo("is now of a Java type");
    }

    private static String hostMismatch(Engine engine, byte[] bytes, Consumer<Vm> setUp) {
        var recorder = new Recorder(_ -> Resolution.fail());
        assertThatThrownBy(() -> Evolution.decode(engine, setUp, bytes, recorder, "m: var x = 1;"))
                .isInstanceOf(StateMismatchException.class);
        return ((Mismatch.HostVariableMissing) recorder.asked.getFirst()).reason();
    }

    @Test
    void aSavedHostVariableTakesItsValueOrMayBeDroppedOrRenamed() {
        var bytes = Evolution.save(engine, vm -> vm.defineVariable("player.gold", ScriptType.I32, 12), "m: var x = 1;");

        var kept = Evolution.decode(
                engine,
                vm -> vm.defineVariable("player.gold", ScriptType.I32, 0),
                bytes,
                Migration.DEFAULT,
                "m: var x = 1;");
        var renamed = Evolution.decode(
                engine,
                vm -> vm.defineVariable("player.coins", ScriptType.I32, 0),
                bytes,
                _ -> Resolution.rename("player.coins"),
                "m: var x = 1;");
        var dropped = Evolution.decode(engine, bytes, _ -> Resolution.drop(), "m: var x = 1;");

        assertThat(kept.hostVariables()).hasToString("[player.gold[12]]");
        assertThat(renamed.hostVariables()).hasToString("[player.coins[12]]");
        assertThat(dropped.hostVariables()).isEmpty();
    }

    @Test
    void aHostVariableWhoseTypeChangedMayKeepTheHostsValueOrConvert() {
        var bytes = Evolution.save(engine, vm -> vm.defineVariable("player.gold", ScriptType.I32, 12), "m: var x = 1;");
        Consumer<Vm> setUp = vm -> vm.defineVariable("player.gold", ScriptType.F32, 0.0f);

        assertThatThrownBy(() -> Evolution.decode(engine, setUp, bytes, Migration.DEFAULT, "m: var x = 1;"))
                .hasMessage(HEADER + "host variable 'player.gold' was of type 'i32' and is now of type 'f32'");
        var reset = Evolution.decode(engine, setUp, bytes, _ -> Resolution.reset(), "m: var x = 1;");
        var converted = Evolution.decode(
                engine, setUp, bytes, _ -> Resolution.convert(value -> (Integer) value / 2.0f), "m: var x = 1;");

        assertThat(reset.hostVariables()).isEmpty();
        assertThat(converted.hostVariables()).hasToString("[player.gold[6.0]]");
    }

    @Test
    void anEventActiveSubscriptionsUseMustBeDeclaredWithTheSameParameterTypes() {
        var saved = "m: fn onHit(x: i32) {}\nvar handle = events.hit.subscribe(onHit);";
        var bytes = Evolution.save(engine, saved);
        var withoutEvent = Engine.builder().build();
        var otherTypes = Engine.builder().declareEvent("hit", ScriptType.F32).build();

        Migration dropHandle =
                mismatch -> mismatch instanceof Mismatch.VariableMissing ? Resolution.drop() : Resolution.fail();
        assertThatThrownBy(() -> Evolution.decode(withoutEvent, bytes, dropHandle, "m: fn onHit(x: i32) {}"))
                .hasMessage(HEADER + "event 'hit' is not declared");
        assertThatThrownBy(() -> Evolution.decode(otherTypes, bytes, dropHandle, "m: fn onHit(x: i32) {}"))
                .hasMessage(HEADER + "event 'hit' has other parameter types");
        var cancelled = Evolution.decode(
                withoutEvent,
                bytes,
                mismatch -> mismatch instanceof Mismatch.VariableMissing ? Resolution.drop() : Resolution.cancel(),
                "m: fn onHit(x: i32) {}");

        assertThat(cancelled.registries()).isEmpty();
        var kept = Evolution.decode(engine, bytes, Migration.DEFAULT, saved);
        assertThat(kept.registries()).hasSize(1);
        assertThat(kept.registries().getFirst().subscriptions()).hasSize(1);
    }

    @Test
    void everyUnresolvedMismatchIsReportedTogetherInTheMatchersOrder() {
        var saved = """
                m:
                struct P { x: i32, y: i32 }
                enum S { A, B }
                var hp = 5;
                var p = P { x: 1, y: 2 };
                var s = S.B;
                var t = 1;
                """;
        var current = """
                m:
                struct P { x: i32 }
                enum S { A }
                var p = P { x: 0 };
                var s = S.A;
                var t = "";
                """;
        var bytes = Evolution.save(engine, "gone: var a = 1;", saved);

        assertThatThrownBy(() -> Evolution.decode(engine, bytes, Migration.DEFAULT, current))
                .isInstanceOf(StateMismatchException.class)
                .hasMessage("""
                        the save does not match the current code (5 unresolved):
                          - module 'gone' is not in the current code
                          - module 'm': variable 'hp' of type 'i32' is not in the current code
                          - module 'm': variable 't' was of type 'i32' and is now of type 'string'
                          - '"""
                        + "m.P' has no field 'y' in the current code\n"
                        + "  - 'm.S' has no variant 'B' in the current code");
    }

    @Test
    void aBindingHostVariableIsCheckedByNameAndTypeOnly() {
        var item = ScriptType.of(SaveFixtures.Item.class);
        var bytes = Evolution.save(
                engine, vm -> vm.defineVariable("player.item", item, new SaveFixtures.Item(1)), "m: var x = 1;");
        Consumer<Vm> asI32 = vm -> vm.defineVariable("player.item", ScriptType.I32, 0);

        assertThatThrownBy(() -> Evolution.decode(engine, bytes, Migration.DEFAULT, "m: var x = 1;"))
                .hasMessage(HEADER + "host variable 'player.item' of type 'Item' is not defined");
        assertThatThrownBy(
                        () -> Evolution.decode(engine, asI32, bytes, _ -> Resolution.convert(v -> v), "m: var x = 1;"))
                .hasMessage(HEADER + "host variable 'player.item' was of type 'Item' and is now of type 'i32' (not"
                        + " accepted: convert(…) is no answer to it)");
        var kept = Evolution.decode(
                engine,
                vm -> vm.defineVariable("player.item", item, new SaveFixtures.Item(2)),
                bytes,
                Migration.DEFAULT,
                "m: var x = 1;");
        var reset = Evolution.decode(engine, asI32, bytes, _ -> Resolution.reset(), "m: var x = 1;");

        assertThat(kept.hostVariables()).isEmpty();
        assertThat(reset.hostVariables()).isEmpty();
        assertThat(reset.report()).hasSize(1);
    }

    @Test
    void anEventMayBeRenamed() {
        var saved = "m: fn onHit(x: i32) {}\nvar handle = events.hit.subscribe(onHit);";
        var bytes = Evolution.save(engine, saved);
        var renamedEvent =
                Engine.builder().declareEvent("strike", ScriptType.I32).build();

        var state = Evolution.decode(
                renamedEvent,
                bytes,
                _ -> Resolution.rename("strike"),
                "m: fn onHit(x: i32) {}\nvar handle = events.strike.subscribe(onHit);");

        assertThat(state.registries()).hasSize(1);
        assertThat(state.registries().getFirst().eventPath()).isEqualTo("strike");
    }

    @Test
    void aMissingCodecFailsByDefaultAndMayBeReplaced() {
        var bytes = Evolution.save(engine, "m: var it = item(7);");
        var withoutCodec = Engine.builder()
                .declareClass(SaveFixtures.Item.class)
                .defineFunction("item", SaveFixtures.ItemSource.class, SaveFixtures.Item::new)
                .build();
        var replacement = new SaveFixtures.Item(3);

        assertThatThrownBy(() -> Evolution.decode(withoutCodec, bytes, Migration.DEFAULT, "m: var it = item(0);"))
                .hasMessage(HEADER + "no codec named 'item' for the value at 'm.it'");
        var state = Evolution.decode(withoutCodec, bytes, _ -> Resolution.replace(replacement), "m: var it = item(0);");

        assertThat(state.modules().getFirst().variables().getFirst().scalars()).containsExactly(replacement);
    }

    @Test
    void aMissingEnumConstantFailsByDefaultAndMayBeReplaced() {
        var bytes = Evolution.save(engine, "m: var d = Direction.SOUTH;");
        var otherConstants = Engine.builder()
                .declareClass(TimeUnit.class, declaration -> declaration.name("Direction"))
                .build();
        var current = "m: var d = Direction.SECONDS;";

        assertThatThrownBy(() -> Evolution.decode(otherConstants, bytes, Migration.DEFAULT, current))
                .hasMessage(HEADER + "enum 'Direction' has no constant 'SOUTH' (value at 'm.d')");
        var state = Evolution.decode(otherConstants, bytes, _ -> Resolution.replace(TimeUnit.DAYS), current);

        assertThat(state.modules().getFirst().variables().getFirst().scalars()).containsExactly(TimeUnit.DAYS);
    }

    @Test
    void aSavedHostArrayMustStillBeSavedWithTheSameColumnsAndMayBeDropped() {
        var saving = Evolution.engineBuilder()
                .declareHostArray("speeds", ScriptType.F32)
                .saveHostArray("speeds")
                .build();
        var bytes =
                Evolution.save(saving, vm -> vm.hostArray("speeds").bind(2, new float[] {1.5f, 2.5f}), "m: var x = 1;");
        Consumer<Vm> bindFloats = vm -> vm.hostArray("speeds").bind(2, new float[2]);
        var notSaved = Evolution.engineBuilder()
                .declareHostArray("speeds", ScriptType.F32)
                .build();
        var otherKind = Evolution.engineBuilder()
                .declareHostArray("speeds", ScriptType.I32)
                .saveHostArray("speeds")
                .build();

        assertThatThrownBy(() -> Evolution.decode(notSaved, bytes, Migration.DEFAULT, "m: var x = 1;"))
                .hasMessage(HEADER + "host array 'speeds': the engine does not save it");
        assertThatThrownBy(() -> Evolution.decode(
                        otherKind,
                        vm -> vm.hostArray("speeds").bind(2, new int[2]),
                        bytes,
                        Migration.DEFAULT,
                        "m: var x = 1;"))
                .hasMessage(HEADER + "host array 'speeds': column 'value' is now of another kind");
        var dropped = Evolution.decode(notSaved, bytes, _ -> Resolution.drop(), "m: var x = 1;");
        var kept = Evolution.decode(saving, bindFloats, bytes, Migration.DEFAULT, "m: var x = 1;");

        assertThat(dropped.hostArrays()).isEmpty();
        assertThat(kept.hostArrays()).hasSize(1);
    }

    @Test
    void aNamedFunctionNotInTheCurrentCodeIsAFunctionMissingThatARenameToAFunctionOfItsTypeAnswers() {
        var saved = "m: fn twice(x: i32) -> i32 { return x * 2; }\nvar f = twice;";
        var current = "m: fn double(x: i32) -> i32 { return x * 2; }\nvar f = double;";

        assertThatThrownBy(() -> decode(saved, Migration.DEFAULT, current))
                .hasMessage(HEADER + "function 'm.twice' of type 'fn(i32) -> i32' is not in the current code, held at"
                        + " 'm.f'");
        assertThatThrownBy(() -> decode(saved, _ -> Resolution.rename("triple"), current))
                .hasMessage(HEADER + "function 'm.twice' of type 'fn(i32) -> i32' is not in the current code, held at"
                        + " 'm.f' (not accepted: rename(\"triple\") names no function of module 'm')");
        var renamed = decode(saved, _ -> Resolution.rename("double"), current);
        var state = decode(saved, Migration.DEFAULT, saved);

        var value = (FunctionValue)
                renamed.modules().getFirst().variables().getFirst().scalars()[0];
        assertThat(value.slot().identity().name()).isEqualTo("double");
        assertThat(state.modules().getFirst().variables().getFirst().scalars()[0])
                .isNotNull();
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
