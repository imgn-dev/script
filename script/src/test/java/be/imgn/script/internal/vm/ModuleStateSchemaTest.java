package be.imgn.script.internal.vm;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.runtime.FunctionIdentity;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.CaptureShape;
import be.imgn.script.internal.semantics.ExpectedResult;
import be.imgn.script.internal.vm.ModuleStateSchema.FieldDefault;
import be.imgn.script.internal.vm.ModuleStateSchema.Handler;
import be.imgn.script.internal.vm.ModuleStateSchema.Lambda;
import be.imgn.script.internal.vm.ModuleStateSchema.MethodRef;
import be.imgn.script.internal.vm.ModuleStateSchema.NamedFunction;
import be.imgn.script.internal.vm.ModuleStateSchema.Variable;
import java.lang.constant.MethodTypeDesc;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.Test;

/// The state schema of a compiled module (milestone 7 design 7.3): its variables with their cells, its types
/// with their defaults, its function table with every lambda literal and handler, numbered as milestone 6
/// design 1.6 counts them, and the same for two compilations of one source.
class ModuleStateSchemaTest {

    private static final String SOURCE = """
            struct Damage { amount: i32 = 3, critical: bool = false }
            enum Shape { Circle(f32), Square { side: f32 }, Empty }
            struct Meters {
                value: f32
                fn doubled(self) -> Meters {
                    return Meters { value: self.value * 2.0 };
                }
                operator -(self) -> Meters {
                    return Meters { value: 0.0 - self.value };
                }
                operator -(self, other: Meters) -> Meters {
                    return Meters { value: self.value - other.value };
                }
            }
            fn apply(f: fn(i32) -> i32, x: i32) -> i32 {
                return f(x);
            }
            export fn adder(a: i32) -> fn(i32) -> fn(i32) -> i32 {
                return fn(b: i32) => fn(c: i32) => a + b + c;
            }
            fn anyAbove(values: List<i32>, limit: i32) -> bool {
                return values.any(fn(x) => apply(fn(y: i32) => y + limit, x) > 10);
            }
            fn tripled(n: i32) -> i32 {
                let triple = fn(x: i32) => x * 3;
                return triple(n) + hit.amount + names.length + match pick { Some(p) => p, None => 0 };
            }
            let hit = Damage { amount: 5 };
            var shape = Shape.Circle(1.5);
            var total: i32 = 0;
            let names = ["a", "b"];
            let pick: Option<i32> = Some(2);
            var callback: fn(i32) -> i32 = fn(x: i32) => x + 1;
            on tick(dt: f32) {
                total = total + 1;
            }
            on tick(dt) {
                print(dt);
            }
            """;

    private static final GlobalScope GLOBALS = ApiAccess.factory()
            .runtimeOf(Engine.builder()
                    .declareEvent("tick", ScriptType.F32)
                    .build()
                    .newVm(_ -> {}))
            .globals()
            .scope();

    @Test
    void theVariablesComeInDeclarationOrderWithTheirCells() {
        var variables = schemaOf(SOURCE).variables();

        assertThat(variables)
                .extracting(Variable::name)
                .containsExactly("hit", "shape", "total", "names", "pick", "callback");
        assertThat(variables).extracting(Variable::mutable).containsExactly(false, true, true, false, false, true);
        assertThat(variables).allMatch(Variable::hasInitializer);
        assertThat(variables.get(0).cellNames()).containsExactly("hit$amount", "hit$critical");
        assertThat(variables.get(2).cellNames()).containsExactly("total");
        assertThat(variables.get(3).cellNames()).containsExactly("names");
        assertThat(variables.get(1).cellNames()).hasSizeGreaterThan(1).allMatch(name -> name.startsWith("shape$"));
    }

    @Test
    void aVariableWhoseInitialiserCannotCompleteHasNoInitialiserMethod() {
        var schema = schemaOf("""
                var ready = false;
                var never: i32 = { while true {} };
                """);

        assertThat(schema.variables()).extracting(Variable::hasInitializer).containsExactly(true, false);
    }

    @Test
    void theTypesCarryTheirLayoutsAndTheDefaultsOfTheirFields() {
        var types = schemaOf(SOURCE).types();

        assertThat(types).extracting(type -> type.layout().typeName()).containsExactly("Damage", "Shape", "Meters");
        var damage = types.getFirst();
        assertThat(damage.defaults()).extracting(FieldDefault::field).containsExactly("amount", "critical");
        assertThat(damage.defaults().getFirst().value())
                .isInstanceOfSatisfying(
                        BoundExpression.IntegerLiteral.class,
                        literal -> assertThat(literal.value()).isEqualTo(3));
        assertThat(types.get(1).defaults()).isEmpty();
        assertThat(types.get(1).layout().variants()).hasSize(3);
    }

    @Test
    void theNamedFunctionsFollowTheModuleInitialiser() {
        var functions = schemaOf(SOURCE).functions();

        assertThat(functions)
                .extracting(function -> function.identity().name())
                .containsExactly(
                        "<module initialiser>",
                        "Meters.doubled",
                        "Meters.operator -(Meters)",
                        "Meters.operator -(Meters,Meters)",
                        "apply",
                        "adder",
                        "anyAbove",
                        "tripled");
        assertThat(functions).extracting(NamedFunction::exported).containsOnlyOnce(true);
        assertThat(functions.getFirst().method()).isEqualTo(new MethodRef("$initialize", descriptor("()V")));
        assertThat(functions.get(4).method()).isEqualTo(new MethodRef("apply", descriptorOfApply()));
    }

    @Test
    void everyLambdaLiteralIsListedWithItsEnclosingChainAndOrdinal() {
        var lambdas = schemaOf(SOURCE).lambdas();

        assertThat(lambdas)
                .extracting(lambda -> lambda.identity().displayText())
                .containsExactly(
                        "adder.<lambda>",
                        "adder.<lambda>.<lambda>",
                        "anyAbove.<lambda>",
                        "anyAbove.<lambda>.<lambda>",
                        "tripled.<lambda>",
                        "<module initialiser>.<lambda>");
        assertThat(lambdas).extracting(lambda -> lambda.identity().ordinal()).containsOnly(1);
        assertThat(lambdas.get(1).identity().enclosing())
                .isEqualTo(lambdas.get(0).identity());
    }

    @Test
    void onlyLambdasWithAValueFormHaveAValueMethod() {
        var lambdas = schemaOf(SOURCE).lambdas();

        var inlined = lambdas.get(2);
        var scopedInsideInlined = lambdas.get(3);
        var direct = lambdas.get(4);
        assertThat(inlined.valueMethod()).isNull();
        assertThat(direct.valueMethod()).isNull();
        assertThat(scopedInsideInlined.valueMethod())
                .isEqualTo(new MethodRef("anyAbove$lambda$1$lambda$1", valueCall("(I)I")));
        assertThat(lambdas.getLast().valueMethod()).isEqualTo(new MethodRef("$initialize$lambda$1", valueCall("(I)I")));
    }

    @Test
    void aLambdaRecordsItsLogicalCapturesAndTheirPhysicalLayout() {
        var lambdas = schemaOf(SOURCE).lambdas();

        var curried = lambdas.get(1);
        assertThat(curried.captures())
                .extracting(ModuleStateSchema.Capture::name)
                .containsExactly("a", "b");
        assertThat(curried.captureLayout())
                .isEqualTo(new CaptureShape(List.of("a", "b"), List.of(), List.of(), List.of()));
        assertThat(lambdas.get(3).captures())
                .extracting(ModuleStateSchema.Capture::name)
                .containsExactly("limit");
        assertThat(lambdas.getLast().captures()).isEmpty();
    }

    @Test
    void theHandlersAreNumberedPerEventWithABodyFingerprint() {
        var handlers = schemaOf(SOURCE).handlers();

        assertThat(handlers)
                .extracting(Handler::identity)
                .containsExactly(
                        FunctionIdentity.handler("test", "tick", 1), FunctionIdentity.handler("test", "tick", 2));
        assertThat(handlers).extracting(Handler::eventPath).containsOnly("tick");
        assertThat(handlers).extracting(handler -> handler.method().name()).containsExactly("on$tick$1", "on$tick$2");
        assertThat(handlers.get(0).bodyFingerprint())
                .isNotEqualTo(handlers.get(1).bodyFingerprint());
    }

    @Test
    void aHandlerBodyFingerprintChangesWithItsBodyOnly() {
        var before = schemaOf(SOURCE).handlers();
        var edited = schemaOf(SOURCE.replace("print(dt);", "print(dt + 1.0);")).handlers();
        var moved = schemaOf("\n// a comment\n" + SOURCE).handlers();

        assertThat(edited.get(0).bodyFingerprint()).isEqualTo(before.get(0).bodyFingerprint());
        assertThat(edited.get(1).bodyFingerprint()).isNotEqualTo(before.get(1).bodyFingerprint());
        assertThat(moved).extracting(Handler::bodyFingerprint).isEqualTo(fingerprintsOf(before));
    }

    @Test
    void twoCompilationsOfOneSourceGiveEqualSchemas() {
        assertThat(describe(schemaOf(SOURCE))).isEqualTo(describe(schemaOf(SOURCE)));
    }

    @Test
    void aSnippetHasNoSchema() {
        var snippet = Compiler.compileSnippet(Source.of("snippet", "1 + 1"), ExpectedResult.ANY, GLOBALS);

        assertThat(snippet.stateSchema()).isNull();
    }

    private static List<Long> fingerprintsOf(List<Handler> handlers) {
        return handlers.stream().map(Handler::bodyFingerprint).toList();
    }

    /// Returns every part of `schema` as text, its types by name and its defaults by their text, so that two
    /// compilations, whose symbols differ, compare equal when they say the same.
    static List<String> describe(ModuleStateSchema schema) {
        var lines = new ArrayList<String>();
        for (var variable : schema.variables()) {
            lines.add("variable " + variable.name() + ": " + variable.type().displayName() + " " + variable.mutable()
                    + " " + variable.hasInitializer() + " " + variable.cellNames() + " "
                    + variable.layoutFingerprint());
        }
        for (var type : schema.types()) {
            var defaults = type.defaults().stream()
                    .map(fieldDefault -> fieldDefault.field() + "="
                            + fieldDefault.value().getClass().getSimpleName())
                    .toList();
            lines.add("type " + type.layout() + " " + defaults + " " + type.layoutFingerprint());
        }
        for (var function : schema.functions()) {
            lines.add("function " + function.identity() + " " + function.type().displayName() + " "
                    + function.exported() + " " + function.method() + " " + function.layoutFingerprint());
        }
        for (var lambda : schema.lambdas()) {
            lines.add("lambda " + lambda.identity() + " " + lambda.type().displayName() + " " + capturesOf(lambda) + " "
                    + lambda.captureLayout() + " " + lambda.valueMethod() + " " + lambda.layoutFingerprint());
        }
        for (var handler : schema.handlers()) {
            lines.add("handler " + handler.identity() + " " + handler.eventPath() + " " + handler.bodyFingerprint()
                    + " " + handler.method() + " " + handler.layoutFingerprint());
        }
        return lines;
    }

    private static List<String> capturesOf(Lambda lambda) {
        return lambda.captures().stream()
                .map(capture -> capture.name() + ": " + capture.type().displayName())
                .toList();
    }

    private static MethodTypeDesc descriptor(String text) {
        return MethodTypeDesc.ofDescriptor(text);
    }

    private static MethodTypeDesc descriptorOfApply() {
        return descriptor("(L" + functionValueClass() + ";I)I");
    }

    private static MethodTypeDesc valueCall(String scalars) {
        return descriptor("(L" + functionValueClass() + ";" + scalars.substring(1));
    }

    private static String functionValueClass() {
        return FunctionValue.class.getName().replace('.', '/');
    }

    /// Returns the schema of `source` compiled as the module `test`.
    static ModuleStateSchema schemaOf(String source) {
        CompilationResult compiled = Compiler.compile(Source.of("test.script", source), "test", GLOBALS);
        assertThat(compiled.diagnostics()).isEmpty();
        return Objects.requireNonNull(compiled.stateSchema());
    }
}
