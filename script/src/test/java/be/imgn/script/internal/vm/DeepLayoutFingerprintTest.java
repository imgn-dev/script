package be.imgn.script.internal.vm;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.CaptureShape;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.semantics.ListType;
import be.imgn.script.internal.vm.ModuleStateSchema.Capture;
import java.util.List;
import org.junit.jupiter.api.Test;

/// The deep layout fingerprints of a module's state schema (milestone 7 design 7.3, 11.2, R2-S6): changed by
/// any change of the layout of a type reached at any depth, or of a function's physical capture layout;
/// unchanged by what is not layout.
class DeepLayoutFingerprintTest {

    private static final String SOURCE = """
            struct Hit { amount: i32 = 1, critical: bool }
            struct Bonus { value: i32 }
            struct Gear { weight: i32, size: i32 }
            struct Wave { hits: List<Hit>, bonus: Option<Bonus>, weigh: fn(Gear) -> i32 }
            enum Outcome { Struck(i32), Missed }
            var wave = Wave { hits: [], bonus: None, weigh: fn(gear: Gear) => gear.weight };
            var outcome = Outcome.Missed;
            var count = 0;
            fn total(hit: Hit) -> i32 {
                return 1;
            }
            fn combine(first: string, second: string) -> fn() -> string {
                return fn() => first + second;
            }
            """;

    @Test
    void unchangedCodeHasEqualFingerprints() {
        assertThat(ModuleStateSchemaTest.describe(ModuleStateSchemaTest.schemaOf(SOURCE)))
                .isEqualTo(ModuleStateSchemaTest.describe(ModuleStateSchemaTest.schemaOf(SOURCE)));
    }

    @Test
    void aFieldReorderedThroughAListChangesTheVariableAndTheFunction() {
        var changed = SOURCE.replace("amount: i32 = 1, critical: bool", "critical: bool, amount: i32 = 1");

        assertThat(variable(changed, "wave")).isNotEqualTo(variable(SOURCE, "wave"));
        assertThat(function(changed, "total")).isNotEqualTo(function(SOURCE, "total"));
        assertThat(variable(changed, "count")).isEqualTo(variable(SOURCE, "count"));
    }

    @Test
    void aFieldRetypedChangesTheFingerprint() {
        var changed = SOURCE.replace("critical: bool", "critical: i32");

        assertThat(variable(changed, "wave")).isNotEqualTo(variable(SOURCE, "wave"));
    }

    @Test
    void aFieldAddedThroughAnOptionChangesTheFingerprint() {
        var changed = SOURCE.replace("struct Bonus { value: i32 }", "struct Bonus { value: i32, extra: bool }");

        assertThat(variable(changed, "wave")).isNotEqualTo(variable(SOURCE, "wave"));
        assertThat(function(changed, "total")).isEqualTo(function(SOURCE, "total"));
    }

    @Test
    void aFieldRemovedThroughAFunctionTypeChangesTheFingerprint() {
        var changed = SOURCE.replace("weight: i32, size: i32", "weight: i32");

        assertThat(variable(changed, "wave")).isNotEqualTo(variable(SOURCE, "wave"));
        assertThat(lambda(changed, 0)).isNotEqualTo(lambda(SOURCE, 0));
    }

    @Test
    void aVariantAddedChangesTheFingerprint() {
        var changed = SOURCE.replace("Struck(i32), Missed", "Struck(i32), Missed, Parried");

        assertThat(variable(changed, "outcome")).isNotEqualTo(variable(SOURCE, "outcome"));
        assertThat(variable(changed, "wave")).isEqualTo(variable(SOURCE, "wave"));
    }

    @Test
    void twoReferenceCapturesSwappedChangeTheFingerprint() {
        var changed = SOURCE.replace("first + second", "second + first");

        var before = ModuleStateSchemaTest.schemaOf(SOURCE).lambdas().get(1);
        var after = ModuleStateSchemaTest.schemaOf(changed).lambdas().get(1);
        assertThat(after.captureLayout().referenceNames()).containsExactly("second", "first");
        assertThat(after.layoutFingerprint()).isNotEqualTo(before.layoutFingerprint());
    }

    @Test
    void aCountedFlagChangesTheFingerprint() {
        var fingerprints = new DeepLayoutFingerprint();
        var type = new FunctionType(List.of(), BuiltinType.UNIT);
        var captures = List.of(new Capture("values", new ListType(BuiltinType.I32)));

        var counted = fingerprints.ofFunction(
                type, captures, new CaptureShape(List.of(), List.of(), List.of("values"), List.of(0)));
        var uncounted = fingerprints.ofFunction(
                type, captures, new CaptureShape(List.of(), List.of(), List.of("values"), List.of()));

        assertThat(counted).isNotEqualTo(uncounted);
    }

    @Test
    void aBodyEditLeavesTheFingerprintsAlone() {
        var changed = SOURCE.replace("return 1;", "return 2;").replace("gear.weight", "gear.weight + 1");

        assertThat(function(changed, "total")).isEqualTo(function(SOURCE, "total"));
        assertThat(lambda(changed, 0)).isEqualTo(lambda(SOURCE, 0));
        assertThat(variable(changed, "wave")).isEqualTo(variable(SOURCE, "wave"));
    }

    @Test
    void aDefaultChangedIsNotALayoutChange() {
        var changed = SOURCE.replace("amount: i32 = 1", "amount: i32 = 2");

        assertThat(variable(changed, "wave")).isEqualTo(variable(SOURCE, "wave"));
        assertThat(function(changed, "total")).isEqualTo(function(SOURCE, "total"));
    }

    @Test
    void aMethodAddedIsNotALayoutChange() {
        var changed = SOURCE.replace("struct Bonus { value: i32 }", """
                struct Bonus {
                    value: i32
                    fn doubled(self) -> i32 {
                        return self.value * 2;
                    }
                }""");

        assertThat(variable(changed, "wave")).isEqualTo(variable(SOURCE, "wave"));
    }

    private static long variable(String source, String name) {
        return ModuleStateSchemaTest.schemaOf(source).variables().stream()
                .filter(variable -> variable.name().equals(name))
                .findFirst()
                .orElseThrow()
                .layoutFingerprint();
    }

    private static long function(String source, String name) {
        return ModuleStateSchemaTest.schemaOf(source).functions().stream()
                .filter(function -> function.identity().name().equals(name))
                .findFirst()
                .orElseThrow()
                .layoutFingerprint();
    }

    private static long lambda(String source, int index) {
        return ModuleStateSchemaTest.schemaOf(source).lambdas().get(index).layoutFingerprint();
    }
}
